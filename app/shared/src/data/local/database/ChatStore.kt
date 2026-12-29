package io.github.kineks0_0.luminaweave.data.local.database

import io.github.kineks0_0.luminaweave.data.local.conversation.RoomConversationStore
import io.github.kineks0_0.luminaweave.data.local.conversation.SavedChat
import io.github.kineks0_0.luminaweave.data.local.conversation.readChats
import io.github.kineks0_0.luminaweave.data.local.library.isScriptPermission
import io.github.kineks0_0.luminaweave.data.local.library.migrateBooks
import io.github.kineks0_0.luminaweave.data.local.library.readLibrary
import io.github.kineks0_0.luminaweave.data.local.model.migrateImageModel
import io.github.kineks0_0.luminaweave.data.local.model.readModels
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import io.github.kineks0_0.luminaweave.data.local.plugin.readPlugins
import io.github.kineks0_0.luminaweave.data.local.preset.PresetStore
import io.github.kineks0_0.luminaweave.data.local.preset.readPresets
import io.github.kineks0_0.luminaweave.data.local.render.readSizes
import io.github.kineks0_0.luminaweave.data.local.settings.applySettings
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import androidx.room.RoomDatabase
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.StartupTimer
import io.github.kineks0_0.luminaweave.domain.chat.ConversationStore
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.plugin.web.DefaultPageHeight
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.ViewChoice
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebFrameSize
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreferences
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.update.UpdatePreferences
import kotlinx.serialization.json.*

internal class ChatStore private constructor(internal val writer: StorageWriter) :
    ConversationStore by RoomConversationStore(writer) {
    constructor(path: String, builder: RoomDatabase.Builder<ChatDatabase>) : this(StorageWriter(path, builder))

    val startup get() = writer.startup
    val display get() = writer.display
    val loaded get() = writer.loaded
    val failed get() = writer.failed
    val errorTrace get() = writer.errorTrace
    fun dismissError() = writer.dismissError()
    fun close() = writer.close()

    private val presets = PresetStore(writer)
    val savingPreset get() = presets.savingPreset
    val presetSaveFailed get() = presets.presetSaveFailed
    fun savePreset(preset: PromptPreset, settings: PromptSettings) = presets.savePreset(preset, settings)

    class Display(prefs: Map<String, Int>) {
        val showNav = prefs["navigation"] != 0
        val roleGrid = prefs["roleGrid"] == 1
        val memoryView = prefs["memoryView"] ?: 0
        val showChatRole = prefs["showChatRole"] != 0
        val showChatModel = prefs["showChatModel"] != 0
        val compactComposer = prefs["compactComposer"] == 1
        val showComposerOptions = prefs["showComposerOptions"] != 0
        val styles = AppearanceSettings.read(prefs)
        val appearance = prefs["appearance"] ?: 0
        val uiScalePercent = prefs["uiScalePercent"] ?: 100
        val markdownImages = prefs["markdownImages"] != 0
        val followSystemFontScale = prefs["followSystemFontScale"] != 0
    }

    data class Saved(
        val initial: Boolean, val choosingRole: Boolean,
        val chats: List<SavedChat>, val library: LibraryData, val developerMode: Boolean,
        val collapseReasoning: Boolean, val hideCompletedReasoning: Boolean,
        val sendAnimation: Int, val streamingAnimation: Int, val smoothStreaming: Boolean, val streamingFollow: Int,
        val tavernPanelLayout: Int, val inlinePages: Boolean,
        val tavernEnabled: Boolean, val tavernHelper: Boolean, val restrictTavernNetwork: Boolean,
        val pageHeight: IntRange, val webPreferences: WebPreferences, val webFrames: Map<WebFrameKey, WebFrameSize>,
        val plugins: List<PluginPackage>,
        val pluginOverrides: Map<Pair<String, Int>, Boolean>,
        val scriptPermissions: Map<String, Boolean> = emptyMap(),
        val views: Map<Int, ViewChoice>, val tavernScopes: Map<String, JsonObject>,
        val nativeSettings: List<NativeRow>, val operations: List<MemoryRow>,
        val updates: UpdatePreferences
    )
}

internal suspend fun ChatDatabase.restore(
    builtIns: List<PluginPackage>, prefs: Map<String, Int>, startup: StartupTimer, importing: Boolean = false
): ChatStore.Saved {
    val version = settings().legacyVersion()
    if (version != null && version < 13) library().migrateBooks(version)
    val previousVersion = version ?: 15
    val initial = "initialized" !in prefs && library().libraryItems().isEmpty()
    if ("initialized" !in prefs) settings().putPreference(PreferenceRow("initialized", 1))
    val previews = conversations().chats()
    val library = library().readLibrary(initial, importing || previousVersion < 4, previews.firstOrNull()?.chat?.role)
    startup.mark("library")
    presets().readPresets(library)
    models().readModels(library)
    migrateImageModel(library)
    startup.mark("presets-models")
    val chats = conversations().readChats(previews, library, previousVersion)
    startup.mark("conversations")
    applySettings(library, previousVersion, prefs)
    val updates = settings().updates()?.let {
        UpdatePreferences(it.automatic, it.prereleases, it.checkedAt, it.ignored)
    } ?: UpdatePreferences()
    val plugins = plugins().readPlugins(builtIns)
    val webPreferences = WebPreferences.read(prefs)
    val frames = if (webPreferences.preview.enabled) frames().readSizes() else emptyMap()
    if (version != null) settings().clearLegacyVersion()
    return ChatStore.Saved(
        initial = initial,
        choosingRole = prefs["choosingRole"] == 1 && chats.none { it.status == ChatStatus.Saved },
        chats = chats,
        library = library,
        developerMode = prefs["developerMode"] == 1,
        sendAnimation = prefs["sendAnimation"] ?: -1,
        streamingAnimation = prefs["streamingAnimation"] ?: -1,
        collapseReasoning = prefs["collapseReasoning"] != 0,
        hideCompletedReasoning = prefs["hideCompletedReasoning"] == 1,
        smoothStreaming = prefs["smoothStreaming"] != 0,
        streamingFollow = prefs["streamingFollow"] ?: -1,
        tavernPanelLayout = prefs["tavernPanelLayout"] ?: -1,
        inlinePages = prefs["inlinePages"] != 0,
        tavernEnabled = prefs["tavernEnabled"] != 0,
        tavernHelper = prefs["tavernHelper"] != 0,
        restrictTavernNetwork = prefs["restrictTavernNetwork"] == 1,
        pageHeight = (prefs["pageMinHeight"] ?: DefaultPageHeight.first)..(prefs["pageMaxHeight"] ?: DefaultPageHeight.last),
        webPreferences = webPreferences,
        webFrames = frames,
        plugins = plugins.installed,
        pluginOverrides = plugins.overrides,
        scriptPermissions = prefs.filterKeys { it.isScriptPermission() }.mapValues { it.value == 1 },
        views = plugins.views,
        tavernScopes = plugins.scopes,
        nativeSettings = nativeData().settings(), operations = nativeData().operations(),
        updates = updates
    )
}
