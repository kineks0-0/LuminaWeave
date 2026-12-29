package io.github.kineks0_0.luminaweave.data.local.backup

import io.github.kineks0_0.luminaweave.data.local.art.ArtRecord
import io.github.kineks0_0.luminaweave.domain.display.StylePrefix
import io.github.kineks0_0.luminaweave.domain.plugin.ArtPluginId

// 分类 → 条目 ID → 显示名。同名条目仍能独立选择。
internal typealias BackupSelection = Map<BackupGroup, Map<String, String>>

internal fun BackupSelection.checkSingleChat() {
    require(get(BackupGroup.Chats)?.size == 1 && get(BackupGroup.Characters).orEmpty().size <= 1)
    require(keys.all { it == BackupGroup.Chats || it == BackupGroup.Characters || it == BackupGroup.Personas ||
        it == BackupGroup.Books || it == BackupGroup.Presets })
}

internal fun serviceOption(id: String) = "service:$id"

internal val preferenceModules = mapOf(
    "prediction" to "输入预测", "display" to "外观与显示", "streaming" to "流式输出", "requests" to "自动重试",
    "books" to "世界书扫描", "tavern" to "酒馆兼容", "developer" to "开发者选项", "updates" to "更新偏好"
)

internal fun preferenceModule(name: String) = when (name) {
    "markdownImages", "appearance", "uiScalePercent", "followSystemFontScale", "navigation", "tokenUnit",
    "roleGrid", "memoryView",
    "showChatRole", "showChatModel", "compactComposer", "showComposerOptions", "sendAnimation" -> "display"
    "streamingAnimation", "smoothStreaming", "streamingFollow", "collapseReasoning", "hideCompletedReasoning" -> "streaming"
    "predictReply", "sendCandidate", "predictionTiming", "predictSuffix", "predictionDelay" -> "prediction"
    "retries" -> "requests"
    "bookBudget", "recursionSteps", "scanDepth", "allowAgentBooks" -> "books"
    "developerMode", "requestTimeInMs", "webMonitor", "webExpanded", "webInterval" -> "developer"
    else -> if (name.startsWith(StylePrefix)) "display" else "tavern"
}

internal fun BackupSelection.toggle(group: BackupGroup, options: Map<String, String>, id: String? = null): BackupSelection {
    val current = get(group).orEmpty()
    val next = when {
        id == null -> if (current.size == options.size) emptyMap() else options
        id in current -> current - id
        else -> current + (id to options.getValue(id))
    }
    return if (next.isEmpty()) this - group else this + (group to next)
}

internal class BackupFilter(private val selection: BackupSelection) {
    private val roles = mutableSetOf<String>()
    private val services = mutableSetOf<String>()

    fun includesArt(record: ArtRecord, missing: Set<String>? = null) = when (record.kind) {
        "chat" -> record.owner in selection[BackupGroup.Chats].orEmpty()
        "role" -> record.owner in selection[BackupGroup.Characters].orEmpty() || record.owner in (missing ?: roles)
        "service" -> "art" in selection[BackupGroup.Preferences].orEmpty()
        "groups", "style" -> ArtPluginId in selection[BackupGroup.Plugins].orEmpty()
        else -> false
    }

    // 会话先于角色、模型配置先于服务读写，附带所选条目依赖的资料。
    fun includes(group: BackupGroup, table: String, missing: Set<String>? = null, field: (String) -> String): Boolean {
        val ids = selection[group].orEmpty()
        if (table == "editor_draft") return field("owner") in ids
        return when (group) {
            BackupGroup.Preferences -> (if (table == "preference") preferenceModule(field("name")) else "updates") in ids
            BackupGroup.Chats -> if (table == "chat") {
                (field("id") in ids).also { if (it) roles.add(field("role")) }
            } else field("chat") in ids
            BackupGroup.Characters -> {
                val id = field(when (table) {
                    "regex_script" -> "owner"
                    "pinned_role" -> "role"
                    else -> "id"
                })
                id in ids || table != "pinned_role" && id in (missing ?: roles)
            }
            BackupGroup.Personas -> field(if (table == "persona_use") "persona" else "id") in ids
            BackupGroup.Books -> field(if (table in listOf("library", "world_book", "book_edit")) "id" else "book") in ids
            BackupGroup.Presets -> field("preset") in ids
            BackupGroup.Models -> when (table) {
                "service" -> field("id").let { it in services || serviceOption(it) in ids }
                "model_config" -> (field("id") in ids).also { if (it) services.add(field("service")) }
                "library" -> field("id") in ids
                else -> field("model") in ids
            }
            BackupGroup.Scripts -> table in ids
            BackupGroup.Plugins -> field(if (table == "developer_plugin") "id" else "plugin") in ids
        }
    }
}
