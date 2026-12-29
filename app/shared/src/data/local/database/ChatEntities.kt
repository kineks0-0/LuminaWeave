package io.github.kineks0_0.luminaweave.data.local.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(tableName = "tavern_scope", primaryKeys = ["scope"])
internal class TavernScopeRow(
    val scope: String,
    val payload: String,
)

@Entity(tableName = "plugin_view", primaryKeys = ["chat"])
internal class PluginViewRow(
    val chat: Int,
    val plugin: String,
    val slot: String,
)

@Entity(tableName = "developer_plugin", primaryKeys = ["id"])
internal class DeveloperPluginRow(
    val id: String,
    val manifest: String?,
    val script: String?,
    val enabled: Boolean,
)

@Entity(tableName = "plugin_setting", primaryKeys = ["plugin"])
internal class PluginSettingRow(
    val plugin: String,
    val defaultEnabled: Boolean,
)

@Entity(tableName = "chat_plugin", primaryKeys = ["chat", "plugin"])
internal class ChatPluginRow(
    val chat: Int,
    val plugin: String,
    val enabled: Boolean,
)

@Entity(tableName = "chat", primaryKeys = ["id"])
internal class ChatRow(
    val id: Int,
    val role: String,
    val title: String,
    val time: String,
    val recent: Long,
    val active: Int,
    val node: Int,
    @ColumnInfo(defaultValue = "'Saved'") val status: String,
)

@Entity(tableName = "branch", primaryKeys = ["chat", "id"])
internal class BranchRow(
    val chat: Int,
    val id: Int,
    val tip: Int,
    val draft: String,
    val waiting: Boolean,
    @ColumnInfo(defaultValue = "0") val visited: Long,
    @ColumnInfo(defaultValue = "-2") val opening: Int,
    @ColumnInfo(defaultValue = "0") val position: Int,
    @ColumnInfo(defaultValue = "0") val memoryVersion: Int = 0,
    val previousMemoryVersion: Int? = null,
)

@Entity(tableName = "message", primaryKeys = ["chat", "id"])
internal class MessageRow(
    val chat: Int,
    val id: Int,
    val parent: Int,
    val fromUser: Boolean,
    val body: String,
    val interrupted: Boolean,
    @ColumnInfo(defaultValue = "0") val revision: Int,
    val sender: String?,
    val sentAt: String?,
)

@Entity(tableName = "web_frame", primaryKeys = ["chat", "branch", "message", "page"])
internal class WebFrameRow(
    val chat: Int,
    val branch: Int,
    val message: Int,
    val revision: Int,
    val page: Int,
    val width: Int,
    val height: Int,
    val replyHeight: Int,
    val layout: String,
    val html: String,
    val picture: ByteArray,
)

@Entity(tableName = "preference", primaryKeys = ["name"])
internal class PreferenceRow(
    val name: String,
    val enabled: Int,
)

@Entity(tableName = "library", primaryKeys = ["id"])
internal class LibraryRow(
    val id: String,
    val kind: String,
    val title: String,
)

@Entity(tableName = "character_card", primaryKeys = ["id"])
internal class CharacterCardRow(
    val id: String,
    val bio: String,
    val personality: String,
    val scenario: String,
    val examples: String,
    val openings: String,
    val chosen: Int,
    val avatar: ByteArray,
    val original: String,
    @ColumnInfo(defaultValue = "'[]'") val openingIds: String,
)

@Entity(tableName = "regex_script", primaryKeys = ["owner"])
internal class RegexScriptRow(
    val owner: String,
    val scripts: String,
)

@Entity(tableName = "book_rules", primaryKeys = ["book"])
internal class BookRulesRow(
    val book: String,
    val rules: String,
)

@Entity(tableName = "world_book", primaryKeys = ["id"])
internal class WorldBookRow(
    val id: String,
    val original: String,
)

@Entity(tableName = "book_edit", primaryKeys = ["id"])
internal class BookEditRow(
    val id: String,
    val cover: ByteArray,
)

@Entity(tableName = "book_entry", primaryKeys = ["book", "position"])
internal class BookEntryRow(
    val book: String,
    val position: Int,
    val title: String,
    val body: String,
    val keywords: String,
    val constant: Boolean,
    val enabled: Boolean,
    val caseSensitive: Boolean,
    val unsupported: String,
    val originalRule: String,
    @ColumnInfo(defaultValue = "'[]'") val secondaryKeys: String,
    @ColumnInfo(defaultValue = "'AnyOf'") val keyCondition: String,
    val scanDepth: Int?,
    @ColumnInfo(defaultValue = "'Default'") val insertionPosition: String,
    val insertionOrder: Double?,
)

@Entity(tableName = "persona", primaryKeys = ["id"])
internal class PersonaRow(
    val id: String,
    val bio: String,
    val avatar: ByteArray,
)

@Entity(tableName = "preset_use", primaryKeys = ["chat"])
internal class PresetUseRow(
    val chat: Int,
    val preset: String,
)

@Entity(tableName = "prompt_setting", primaryKeys = ["preset"])
internal class PromptSettingRow(
    val preset: String,
    val character: Boolean,
    val persona: Boolean,
    val examples: Boolean,
    val books: Boolean,
    val depth: Int?,
    val historyLimit: Int,
    val title: String?,
    val blocks: String?,
    @ColumnInfo(defaultValue = "20") val keepRecent: Int,
    val compression: String?,
)

@Entity(tableName = "role_book", primaryKeys = ["role", "book"])
internal class RoleBookRow(
    val role: String,
    val book: String,
)

@Entity(tableName = "persona_use", primaryKeys = ["chat", "branch", "node"])
internal class PersonaUseRow(
    val chat: Int,
    val branch: Int,
    val node: Int,
    val persona: String,
)

@Entity(tableName = "model_use", primaryKeys = ["chat"])
internal class ModelUseRow(
    val chat: Int,
    val model: String,
)

@Entity(tableName = "service", primaryKeys = ["id"])
internal class ServiceRow(
    val id: String,
    val name: String,
    val url: String,
    val credential: ByteArray,
    val requiresKey: Boolean,
    @ColumnInfo(defaultValue = "'ChatCompletions'") val protocol: String,
    val balanceRule: String? = null,
)

@Entity(tableName = "model_config", primaryKeys = ["id"], indices = [Index(value = ["service", "model"], unique = true)])
internal class ModelConfigRow(
    val id: String,
    val service: String,
    val model: String,
    val capacity: Int,
    val maxOutput: Int,
    val tokenizer: String?,
    val modalities: String?,
    val generation: String?,
)

@Entity(tableName = "model_limits", primaryKeys = ["model"])
internal class ModelLimitsRow(
    val model: String,
    val maxInput: Int?,
    val outputLimit: Int?,
    val estimated: Boolean,
)

@Entity(tableName = "update_settings", primaryKeys = ["id"])
internal class UpdateSettingsRow(
    val id: Int,
    val automatic: Boolean,
    val prereleases: Boolean,
    val checkedAt: Long,
    val ignored: String,
)

@Entity(tableName = "model_catalog", primaryKeys = ["id"])
internal class ModelCatalogRow(
    val id: Int,
    val data: String,
)

@Entity(tableName = "model_thinking", primaryKeys = ["model"])
internal class ModelThinkingRow(
    val model: String,
    val levels: String,
    val detected: Boolean,
    val defaultLevel: String?,
    val chat: String?,
    val compression: String?,
    val organization: String?,
    val title: String,
    val enabled: Boolean?,
)

@Entity(tableName = "request_part", primaryKeys = ["chat", "position"])
internal class RequestPartRow(
    val chat: Int,
    val position: Int,
    val node: Int,
    val sentAt: Long,
    val role: String,
    val body: String,
    val source: String,
    @ColumnInfo(defaultValue = "''") val speaker: String,
    @ColumnInfo(defaultValue = "'{}'") val origins: String,
    @ColumnInfo(defaultValue = "'Fixed'") val purpose: String,
)

@Entity(tableName = "pinned_role", primaryKeys = ["role"])
internal class PinnedRoleRow(
    val role: String,
)

@Entity(tableName = "message_extension", primaryKeys = ["chat", "message", "owner"])
internal class MessageExtensionRow(
    val chat: Int,
    val message: Int,
    val owner: String,
    val revision: Int,
    val payload: String,
)

@Entity(tableName = "global_book", primaryKeys = ["book"])
internal class GlobalBookRow(
    val book: String,
)

@Entity(tableName = "persona_book", primaryKeys = ["persona", "book"])
internal class PersonaBookRow(
    val persona: String,
    val book: String,
)

@Entity(tableName = "chat_book", primaryKeys = ["chat", "book"])
internal class ChatBookRow(
    val chat: Int,
    val book: String,
    val linked: Boolean,
    val disabled: Boolean,
)

@Entity(tableName = "chat_summary", primaryKeys = ["chat", "branch", "version"])
internal class ChatSummaryRow(
    val chat: Int,
    val branch: Int,
    val version: Int,
    val atCount: Int,
    val covered: Int,
    val baseVersion: Int?,
    val body: String,
    @ColumnInfo(defaultValue = "0") val stale: Boolean = false,
    val details: String? = null,
)

@Entity(tableName = "request_scope", primaryKeys = ["chat"])
internal class RequestScopeRow(
    val chat: Int,
    val branch: Int,
    val preset: String,
    val endpoint: String,
    val model: String,
)
