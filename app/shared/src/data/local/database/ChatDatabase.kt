package io.github.kineks0_0.luminaweave.data.local.database

import io.github.kineks0_0.luminaweave.data.local.art.ArtDao
import io.github.kineks0_0.luminaweave.data.local.art.ArtImageRow
import io.github.kineks0_0.luminaweave.data.local.art.ArtRecord
import io.github.kineks0_0.luminaweave.data.local.conversation.ConversationDao
import io.github.kineks0_0.luminaweave.data.local.library.EditorDraftRow
import io.github.kineks0_0.luminaweave.data.local.library.LibraryDao
import io.github.kineks0_0.luminaweave.data.local.model.ModelDao
import io.github.kineks0_0.luminaweave.data.local.plugin.*
import io.github.kineks0_0.luminaweave.data.local.preset.PresetDao
import io.github.kineks0_0.luminaweave.data.local.render.RenderDao
import io.github.kineks0_0.luminaweave.data.local.render.RenderRow
import io.github.kineks0_0.luminaweave.data.local.render.WebFrameDao
import io.github.kineks0_0.luminaweave.data.local.settings.SettingsDao
import androidx.room.*

@Database(
    entities = [
        MemoryRow::class,
        NativeRow::class,
        ArtRecord::class,
        ArtImageRow::class,
        TavernScopeRow::class,
        PluginViewRow::class,
        DeveloperPluginRow::class,
        PluginSettingRow::class,
        ChatPluginRow::class,
        ChatRow::class,
        BranchRow::class,
        MessageRow::class,
        WebFrameRow::class,
        RenderRow::class,
        PreferenceRow::class,
        LibraryRow::class,
        CharacterCardRow::class,
        RegexScriptRow::class,
        BookRulesRow::class,
        WorldBookRow::class,
        BookEditRow::class,
        BookEntryRow::class,
        EditorDraftRow::class,
        PersonaRow::class,
        PresetUseRow::class,
        PromptSettingRow::class,
        RoleBookRow::class,
        PersonaUseRow::class,
        ModelUseRow::class,
        ServiceRow::class,
        ModelConfigRow::class,
        ModelLimitsRow::class,
        UpdateSettingsRow::class,
        ModelCatalogRow::class,
        ModelThinkingRow::class,
        RequestPartRow::class,
        PinnedRoleRow::class,
        MessageExtensionRow::class,
        GlobalBookRow::class,
        PersonaBookRow::class,
        ChatBookRow::class,
        ChatSummaryRow::class,
        RequestScopeRow::class,
    ],
    version = 29
)
@ConstructedBy(ChatDatabaseConstructor::class)
internal abstract class ChatDatabase : RoomDatabase() {
    abstract fun nativeData(): NativeDao
    abstract fun art(): ArtDao
    abstract fun conversations(): ConversationDao
    abstract fun library(): LibraryDao
    abstract fun presets(): PresetDao
    abstract fun models(): ModelDao
    abstract fun plugins(): PluginDao
    abstract fun renders(): RenderDao
    abstract fun frames(): WebFrameDao
    abstract fun settings(): SettingsDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object ChatDatabaseConstructor : RoomDatabaseConstructor<ChatDatabase> {
    override fun initialize(): ChatDatabase
}

@androidx.compose.runtime.Composable
internal expect fun chatStoreFactory(): (String) -> ChatStore
