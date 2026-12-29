package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import io.github.kineks0_0.luminaweave.domain.chat.*
import kotlinx.serialization.json.*

internal const val TavernMessageOwner = "luminaweave.tavern:message"
private const val OpeningDataOwner = "luminaweave.tavern:opening-data"
internal val ChatMessage.tavernDataKey get() = extension(OpeningDataOwner) ?: variableKey
internal val ChatMessage.tavernMetadata get() = jsonExtension(TavernMessageOwner)
internal val ChatMessage.hiddenFromPrompt get() = pagedHidden ?: (tavernMetadata?.get("is_hidden") == JsonPrimitive(true))

// 预算按可见消息计数，摘要进度和提取到的记忆仍用分支原始位置。
internal fun List<ChatMessage>.visibleIndices(from: Int = 0) =
    (from until size).filterNot { this[it].hiddenFromPrompt }

internal fun hiddenExtension(revision: Int) =
    mapOf(TavernMessageOwner to MessageExtension(revision, """{"is_hidden":true}"""))

private val metadataKeys = setOf("role", "name", "is_hidden", "extra", "swipe_id", "swipes", "swipes_info", "swipes_data")

internal data class TavernRow(val original: ChatMessage?, val patch: JsonObject) {
    // 批量写回时，助手会为每行补齐 role。相同正文和楼层变量不改变消息树。
    fun keeps(message: ChatMessage): Boolean {
        if (original !== message) return false
        if (patch.isEmpty()) return true
        val metadata = message.tavernMetadata
        return patch.all { (key, value) ->
            when (key) {
                "data" -> true
                "text" -> value.jsonPrimitive.content == message.text
                "role" -> value.jsonPrimitive.content == (metadata?.get(key)?.jsonPrimitive?.content
                    ?: if (message.fromUser) "user" else "assistant")
                "is_hidden" -> value == JsonPrimitive(message.hiddenFromPrompt)
                else -> metadata?.get(key) == value
            }
        }
    }

    private val metadata get() = JsonObject(original?.tavernMetadata.orEmpty() + patch.filterKeys { it in metadataKeys })

    // 共用开场白的分支各自保存网页状态。变量继续使用原键，后续楼层的写入仍按所在路径生效。
    fun editOpening(): ChatMessage {
        val first = requireNotNull(original)
        val revision = first.contentRevision + 1
        val extensions = buildMap {
            put(OpeningDataOwner, MessageExtension(revision, first.tavernDataKey))
            put(TavernMessageOwner, MessageExtension(revision, metadata.toString()))
            for ((owner, data) in first.extensions) {
                if (!owner.startsWith(TavernPagePrefix) || data.basedOnRevision != first.contentRevision) continue
                val page = data.json - "analysis"
                if (page.isNotEmpty()) put(owner, MessageExtension(revision, JsonObject(page).toString()))
            }
        }
        return first.copy(text = patch.getValue("text").jsonPrimitive.content, contentRevision = revision,
            extensions = extensions).withVariableCommands()
    }

    fun message(
        id: Int, parent: Int, sender: String?, from: Int, to: Int, keys: MutableMap<String, String>,
        preserveCommands: Boolean = false
    ): ChatMessage {
        val text = patch["text"]?.jsonPrimitive?.content ?: requireNotNull(original).text
        val user = patch["role"]?.let { it.jsonPrimitive.content == "user" } ?: requireNotNull(original).fromUser
        val metadata = this.metadata
        val changed = original == null || original.text != text || original.fromUser != user
        val item = ChatMessage(id, parent, user, text, senderId = if (user) original?.senderId ?: sender else null,
            sentAt = original?.sentAt ?: messageTime(), contentRevision = original?.contentRevision ?: 0)
        if (original != null) keys[original.tavernDataKey] = item.variableKey
        val previous = original?.jsonExtension(tavernPageOwner(from))
        val data = buildJsonObject {
            previous?.get("messages")?.jsonObject?.forEach { (key, value) -> put(keys[key] ?: key, value) }
            patch["data"]?.let { put(item.variableKey, it.jsonObject) }
        }
        val page = buildJsonObject {
            previous?.forEach { (key, value) -> if (key != "messages" && !(changed && key == "analysis")) put(key, value) }
            if (data.isNotEmpty()) put("messages", data)
        }
        val extensions = buildMap {
            if (!changed) original.extensions.forEach { (owner, value) ->
                if (!owner.startsWith(TavernPagePrefix) && owner != OpeningDataOwner) put(owner, value)
            }
            if (metadata.isNotEmpty()) put(TavernMessageOwner, MessageExtension(item.contentRevision, metadata.toString()))
            if (page.isNotEmpty()) put(tavernPageOwner(to), MessageExtension(item.contentRevision, page.toString()))
        }
        val row = item.copy(extensions)
        return if (preserveCommands) row.keepVariableCommands() else row.withVariableCommands()
    }
}

internal class TavernEdits(val rows: List<TavernRow>, val shared: Int, val opening: TavernRow? = null)

internal fun List<ChatMessage>.applyTavernEdits(edits: JsonArray, hasOpening: Boolean): TavernEdits {
    val rows = map { TavernRow(it, JsonObject(emptyMap())) }.toMutableList()
    for (op in edits.map { it.jsonObject }) {
        val at = op.getValue("at").jsonPrimitive.int
        val remove = op.getValue("remove").jsonPrimitive.int
        val added = op.getValue("rows").jsonArray
        require(remove in 0..1 && at in 0..(rows.size - remove) && (remove == 0 || added.size <= 1))
        if ("middle" in op) {
            val middle = op.getValue("middle").jsonPrimitive.int
            val end = op.getValue("end").jsonPrimitive.int
            require(at < middle && middle < end && end <= rows.size && remove == 0 && added.isEmpty())
            val range = rows.subList(at, end)
            range.reverse()
            range.subList(0, end - middle).reverse()
            range.subList(end - middle, range.size).reverse()
            continue
        }
        val old = if (remove == 1) rows.removeAt(at) else null
        rows.addAll(at, added.map {
            val patch = it.jsonObject
            require(patch["role"]?.jsonPrimitive?.content in setOf("system", "user", "assistant"))
            require(old != null || patch["text"]?.jsonPrimitive?.isString == true)
            TavernRow(old?.original, JsonObject(old?.patch.orEmpty() + patch))
        })
    }
    val limit = minOf(size, rows.size)
    val shared = (0 until limit).firstOrNull { !rows[it].keeps(this[it]) } ?: limit
    // 只改当前开场白时保留消息 ID 和后续对话。切换候选和重排仍走各自的分支逻辑。
    if (hasOpening && shared == 0 && size == rows.size && isNotEmpty()) {
        val row = rows.first()
        val text = row.patch["text"]?.jsonPrimitive?.content
        if (row.original === first() && !first().fromUser && row.patch["role"] == JsonPrimitive("assistant") &&
            "swipe_id" !in row.patch && text != null && text != first().text && (1 until size).all { rows[it].keeps(this[it]) }) {
            return TavernEdits(rows, size, row)
        }
    }
    return TavernEdits(rows, shared)
}

// 共同历史的改动会创建新会话环境。只传递本次变更的事件，不向脚本暴露原分支。
internal fun List<TavernRow>.cardEvents(start: Int, oldSize: Int) = buildJsonArray {
    fun event(name: String, index: Int, type: String? = null) = addJsonArray {
        add(name)
        add(index)
        type?.let { add(it) }
    }
    if (this@cardEvents.count { it.original != null } < oldSize - start) event("message_deleted", start + this@cardEvents.size)
    for ((i, row) in this@cardEvents.withIndex()) {
        if (row.patch.isEmpty()) continue
        val index = start + i
        val user = row.patch["role"] == JsonPrimitive("user")
        when {
            row.original == null -> event(if (user) "message_sent" else "message_received", index, "extension")
            "swipe_id" in row.patch -> event("message_swiped", index)
            else -> {
                event("message_edited", index)
                event("message_updated", index)
            }
        }
        event(if (user) "user_message_rendered" else "character_message_rendered", index)
    }
}
