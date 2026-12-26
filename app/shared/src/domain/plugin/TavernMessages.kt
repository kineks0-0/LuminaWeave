package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.chat.*
import kotlinx.serialization.json.*

internal const val TavernMessageOwner = "luminaweave.tavern:message"
internal val ChatMessage.tavernMetadata get() = extension(TavernMessageOwner)?.let { Json.parseToJsonElement(it).jsonObject }
internal val ChatMessage.hiddenFromPrompt get() = pagedHidden ?: (tavernMetadata?.get("is_hidden") == JsonPrimitive(true))

// 预算按可见消息计数，摘要进度和提取到的记忆仍用分支原始位置。
internal fun List<ChatMessage>.visibleIndices(from: Int = 0) =
    (from until size).filterNot { this[it].hiddenFromPrompt }

internal fun hiddenExtension(revision: Int) =
    mapOf(TavernMessageOwner to MessageExtension(revision, """{"is_hidden":true}"""))

private val metadataKeys = setOf("role", "name", "is_hidden", "extra", "swipe_id", "swipes", "swipes_info", "swipes_data")

internal data class TavernRow(val original: ChatMessage?, val patch: JsonObject) {
    fun message(id: Int, parent: Int, sender: String?, from: Int, to: Int, keys: MutableMap<String, String>): ChatMessage {
        val text = patch["text"]?.jsonPrimitive?.content ?: requireNotNull(original).text
        val user = patch["role"]?.let { it.jsonPrimitive.content == "user" } ?: requireNotNull(original).fromUser
        val metadata = JsonObject(original?.tavernMetadata.orEmpty() + patch.filterKeys { it in metadataKeys })
        val changed = original == null || original.text != text || original.fromUser != user
        val item = ChatMessage(id, parent, user, text, senderId = if (user) original?.senderId ?: sender else null,
            sentAt = original?.sentAt ?: messageTime(), contentRevision = original?.contentRevision ?: 0)
        if (original != null) keys[original.variableKey] = item.variableKey
        val previous = original?.extension(tavernPageOwner(from))?.let { Json.parseToJsonElement(it).jsonObject }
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
                if (!owner.startsWith("luminaweave.tavern:page:")) put(owner, value)
            }
            if (metadata.isNotEmpty()) put(TavernMessageOwner, MessageExtension(item.contentRevision, metadata.toString()))
            if (page.isNotEmpty()) put(tavernPageOwner(to), MessageExtension(item.contentRevision, page.toString()))
        }
        return item.copy(extensions).withVariableCommands()
    }
}

internal fun List<ChatMessage>.applyTavernEdits(edits: JsonArray): List<TavernRow> {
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
    return rows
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
