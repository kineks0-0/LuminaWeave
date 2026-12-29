package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernMessageOwner
import kotlinx.serialization.json.*

private fun JsonElement.flag() = requireNotNull(jsonPrimitive.booleanOrNull)

internal fun readTavernChat(text: String, onError: (String) -> Unit): ChatArchive? {
    val main = mutableListOf<ChatMessage>()
    val alternatives = mutableListOf<Branch>()
    val omitted = linkedSetOf<String>()
    fun inspectExtra(extra: JsonObject?) {
        if (extra.isNullOrEmpty()) return
        if ("image" in extra || "file" in extra || "media" in extra) omitted.add("附件")
        omitted.add("消息扩展数据")
    }

    var header = false
    var roleName = ""
    var count = 0
    var hiddenCount = 0
    for ((index, line) in text.lineSequence().withIndex()) {
        if (line.isBlank()) continue
        try {
            val row = Json.parseToJsonElement(line).jsonObject
            val extra = row["extra"] as? JsonObject
            if (row["group_id"]?.jsonPrimitive?.contentOrNull != null || row["is_group"] == JsonPrimitive(true) ||
                ("original_avatar" in row && extra?.containsKey("gen_id") == true)) {
                onError("目前仅支持 SillyTavern 单人聊天记录")
                return null
            }
            if (!header && main.isEmpty() && "mes" !in row && ("chat_metadata" in row || "character_name" in row)) {
                header = true
                roleName = row["character_name"]?.jsonPrimitive?.contentOrNull?.takeUnless { it == "unused" }.orEmpty()
                if (row["chat_metadata"]?.jsonObject?.isNotEmpty() == true) omitted.add("会话扩展设置")
                continue
            }

            val body = requireNotNull(row["mes"]).jsonPrimitive.also { require(it.isString) }.content
            val user = requireNotNull(row["is_user"]).flag()
            val system = row["is_system"]?.flag() == true
            val hidden = row["is_hidden"]?.flag() == true || system
            val name = row["name"]?.jsonPrimitive?.contentOrNull
            if (roleName.isBlank() && !user && !hidden) roleName = name.orEmpty()
            val metadata = buildJsonObject {
                if (hidden) put("is_hidden", true)
                if (!name.isNullOrBlank()) put("name", name)
            }
            val extensions = if (metadata.isEmpty()) emptyMap()
                else mapOf(TavernMessageOwner to MessageExtension(0, metadata.toString()))
            val parent = main.lastOrNull()?.id ?: 0
            inspectExtra(extra)
            if ("variables" in row) omitted.add("消息扩展数据")

            fun message(value: String, time: String?): ChatMessage {
                if (hidden) hiddenCount++
                return ChatMessage(++count, parent, user, value, extensions = extensions, sentAt = time)
            }

            // 只有酒馆选中的版本承接后文，mes 保留用户对该版本的最后一次编辑。
            val swipes = row["swipes"]?.takeUnless { it is JsonNull }?.jsonArray.orEmpty()
            val selected = row["swipe_id"]?.jsonPrimitive?.intOrNull
                ?: swipes.indexOfFirst { it.jsonPrimitive.contentOrNull == body }
            if (swipes.isNotEmpty()) require(selected in swipes.indices)
            val info = row["swipe_info"] as? JsonArray
            for (item in info.orEmpty()) inspectExtra((item as? JsonObject)?.get("extra") as? JsonObject)
            fun time(i: Int) = (info?.getOrNull(i) as? JsonObject)?.get("send_date")?.jsonPrimitive?.contentOrNull
            for ((i, swipe) in swipes.withIndex()) {
                if (i == selected) continue
                require(swipe.jsonPrimitive.isString)
                val reply = message(swipe.jsonPrimitive.content, time(i))
                alternatives.add(Branch(alternatives.size + 2, main + reply))
            }
            main.add(message(body, row["send_date"]?.jsonPrimitive?.contentOrNull ?: time(selected)))
        } catch (_: IllegalArgumentException) {
            onError("第 ${index + 1} 行无法解析，请检查 SillyTavern 聊天记录")
            return null
        }
    }
    if (main.isEmpty()) return null
    return ChatArchive(ChatFormat.SillyTavern, count, listOf(Branch(1, main)) + alternatives,
        roleName = roleName, hiddenCount = hiddenCount, omitted = omitted)
}
