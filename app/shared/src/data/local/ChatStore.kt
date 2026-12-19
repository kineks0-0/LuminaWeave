package io.github.kineks0_0.luminaweave.data.local

import androidx.room.RoomDatabase
import io.github.kineks0_0.luminaweave.domain.chat.ConversationStore
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.plugin.DefaultPageHeight
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.ViewChoice
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameSize
import io.github.kineks0_0.luminaweave.domain.plugin.WebPreferences
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.update.UpdatePreferences
import kotlinx.serialization.json.*

internal class ChatStore private constructor(internal val writer: StorageWriter) :
    ConversationStore by RoomConversationStore(writer) {
    constructor(builder: RoomDatabase.Builder<ChatDatabase>) : this(StorageWriter(builder))

    val loaded get() = writer.loaded
    val failed get() = writer.failed
    val operationFailed get() = writer.operationFailed
    fun dismissError() = writer.dismissError()
    fun close() = writer.close()

    private val presets = PresetStore(writer)
    val savingPreset get() = presets.savingPreset
    val presetSaveFailed get() = presets.presetSaveFailed
    fun savePreset(preset: PromptPreset, settings: PromptSettings) = presets.savePreset(preset, settings)

    data class Saved(
        val chats: List<SavedChat>, val library: LibraryData, val showNav: Boolean, val developerMode: Boolean,
        val appearance: Int, val streamingAnimation: Int, val smoothStreaming: Boolean, val streamingFollow: Int,
        val uiScalePercent: Int, val followSystemFontScale: Boolean, val inlinePages: Boolean,
        val tavernEnabled: Boolean, val tavernHelper: Boolean, val restrictTavernNetwork: Boolean,
        val pageHeight: IntRange, val webPreferences: WebPreferences, val webFrames: Map<WebFrameKey, WebFrameSize>,
        val plugins: List<PluginPackage>,
        val pluginOverrides: Map<Pair<String, Int>, Boolean>,
        val views: Map<Int, ViewChoice>, val catalog: String?, val tavernScopes: Map<String, JsonObject>,
        val updates: UpdatePreferences
    )
}

internal suspend fun ChatDatabase.restore(builtIns: List<PluginPackage>): ChatStore.Saved {
    val version = settings().legacyVersion()
    if (version != null && version < 13) library().migrateBooks(version)
    val previousVersion = version ?: 15
    val library = library().readLibrary()
    presets().readPresets(library)
    models().readModels(library)
    val chats = conversations().readChats(library, previousVersion)
    val prefs = readSettings(library, previousVersion)
    val updates = settings().updates()?.let {
        UpdatePreferences(it.automatic, it.prereleases, it.checkedAt, it.ignored)
    } ?: UpdatePreferences()
    val catalog = models().catalog()
    val plugins = plugins().readPlugins(builtIns)
    val webPreferences = WebPreferences.read(prefs)
    val frames = if (webPreferences.preview.enabled) frames().readSizes() else emptyMap()
    if (version != null) settings().clearLegacyVersion()
    return ChatStore.Saved(
        chats = chats,
        library = library,
        showNav = prefs["navigation"] != 0,
        developerMode = prefs["developerMode"] == 1,
        appearance = prefs["appearance"] ?: 0,
        streamingAnimation = prefs["streamingAnimation"] ?: 0,
        smoothStreaming = prefs["smoothStreaming"] == 1,
        streamingFollow = prefs["streamingFollow"] ?: -1,
        uiScalePercent = prefs["uiScalePercent"] ?: 100,
        followSystemFontScale = prefs["followSystemFontScale"] != 0,
        inlinePages = prefs["inlinePages"] == 1,
        tavernEnabled = prefs["tavernEnabled"] == 1,
        tavernHelper = prefs["tavernHelper"] != 0,
        restrictTavernNetwork = prefs["restrictTavernNetwork"] == 1,
        pageHeight = (prefs["pageMinHeight"] ?: DefaultPageHeight.first)..(prefs["pageMaxHeight"] ?: DefaultPageHeight.last),
        webPreferences = webPreferences,
        webFrames = frames,
        plugins = plugins.installed,
        pluginOverrides = plugins.overrides,
        views = plugins.views,
        catalog = catalog,
        tavernScopes = plugins.scopes,
        updates = updates
    )
}
