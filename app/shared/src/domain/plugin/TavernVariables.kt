package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import kotlinx.serialization.json.*

internal const val TavernStopped = "luminaweave.tavern:stopped"

/** 楼层以消息及正文版本定位。没有变化的楼层共用同一份只读状态。 */
internal data class TavernFrames(
    val initial: JsonObject? = null,
    val stats: Map<String, JsonObject> = emptyMap(),
    val scopes: JsonObject = JsonObject(emptyMap()),
    val applied: Map<String, List<String>> = emptyMap(),
    val details: Map<String, JsonObject> = emptyMap()
) {
    fun stat(message: ChatMessage?) = if (message == null) initial else stats[message.variableKey]
}

private const val VariablesOwner = "luminaweave.tavern:variables"
private val variableMacro = Regex(
    """\{\{(?:(?:setvar|addvar)::[^{}:]+::[^{}]*|(?:getvar|incvar|decvar|hasvar|varexists|deletevar|flushvar)::[^{}:]+)\}\}""",
    RegexOption.IGNORE_CASE
)

private fun Map<String, String>.readVariable(action: String, key: String): String? = when (action) {
    "getvar" -> this[key].orEmpty()
    "hasvar", "varexists" -> containsKey(key).toString()
    else -> null
}

private fun Map<String, String>.expandReads(text: String): String {
    if ("{{" !in text) return text
    return variableMacro.replace(text) {
        val token = it.value.substring(2, it.value.length - 2)
        readVariable(token.substringBefore("::").lowercase(), token.substringAfter("::").trim()) ?: it.value
    }
}

internal fun MutableMap<String, String>.applyVariable(token: String, typed: MutableMap<String, JsonElement>? = null): String? {
    val action = token.substringBefore("::").lowercase()
    val args = token.substringAfter("::", "")
    val key = args.substringBefore("::").trim()
    if (key.isEmpty()) return null
    val value = args.substringAfter("::", "")
    when (action) {
        "setvar" -> this[key] = value
        "deletevar", "flushvar" -> remove(key)
        "addvar", "incvar", "decvar" -> {
            val delta = when (action) {
                "incvar" -> "1"
                "decvar" -> "-1"
                else -> value
            }
            val current = this[key].orEmpty()
            val number = current.ifEmpty { "0" }.toDoubleOrNull()
            val amount = delta.toDoubleOrNull()
            this[key] = if (number != null && amount != null) (number + amount).toString().removeSuffix(".0")
                else current + delta
        }
        else -> return readVariable(action, key)
    }
    typed?.remove(key)
    return if (action == "incvar" || action == "decvar") getValue(key) else ""
}

// 记录原文中的指令与位置，保留相对增减。修改共同历史后可以从分叉点之前重新计算。
private fun ChatMessage.variableCommands() = buildJsonObject {
    for (match in variableMacro.findAll(text)) put(match.range.first.toString(), match.value)
}

internal fun ChatMessage.withVariableCommands(): ChatMessage {
    if (fromUser || interrupted || "{{" !in text) return this
    val commands = variableCommands()
    if (commands.isEmpty()) return this
    val data = MessageExtension(contentRevision, commands.toString())
    return copy(extensions = extensions + (VariablesOwner to data))
}

// 同一消息可被多个分支共享。网页操作只归属于点击时的分支及此后从这里分出的路径。
internal fun tavernPageOwner(branch: Int) = "luminaweave.tavern:page:$branch"
internal val ChatMessage.variableKey get() = "$id:$contentRevision"

/** 只沿给定路径读取已完成的回复。历史正文按当时的值展开，当前值供状态栏和下一轮提示词使用。 */
internal class TavernStory(path: List<ChatMessage>, branch: Int = 0, private val frames: TavernFrames = TavernFrames()) {
    private val latest = path.lastOrNull { !it.interrupted }
    private val typed = mutableMapOf<String, JsonElement>()
    private val updates = mutableMapOf<String, String>()
    fun update(message: ChatMessage) = updates[message.variableKey]
    private val messageData = mutableMapOf<String, JsonElement>()
    fun data(message: ChatMessage) = messageData[message.variableKey] ?: JsonObject(emptyMap())
    val variables get() = JsonObject(values.mapValues { (key, value) -> typed[key] ?: JsonPrimitive(value) })

    private val rendered = mutableMapOf<Int, String>()
    val values: Map<String, String> = buildMap {
        for (message in path) {
            if (message.interrupted) continue
            render(message)
            val changes = message.extension(tavernPageOwner(branch)) ?: continue
            val patch = Json.parseToJsonElement(changes).jsonObject
            patch["analysis"]?.jsonPrimitive?.contentOrNull?.let { updates[message.variableKey] = it }
            messageData.putAll(patch["messages"]?.jsonObject.orEmpty())
            for ((key, value) in patch["chat"]?.jsonObject.orEmpty()) {
                if (value == JsonNull) {
                    remove(key)
                    typed.remove(key)
                } else {
                    this[key] = if (value is JsonPrimitive) value.content else value.toString()
                    typed[key] = value
                }
            }
        }
    }

    private fun MutableMap<String, String>.render(message: ChatMessage) {
        if (message.fromUser) {
            val text = expandReads(message.text)
            if (text != message.text) rendered[message.id] = text
            return
        }
        val commands = message.extension(VariablesOwner)?.let { Json.parseToJsonElement(it).jsonObject }
            ?: if (message.parentId == 0) message.variableCommands() else return
        if (commands.isEmpty()) return
        var start = 0
        rendered[message.id] = buildString {
            for ((offset, item) in commands) {
                val token = item.jsonPrimitive.content
                val index = offset.toInt()
                append(message.text, start, index)
                val command = token.substring(2, token.length - 2)
                append(applyVariable(command, typed) ?: token)
                start = index + token.length
            }
            append(message.text, start, message.text.length)
        }.trim()
    }

    fun text(message: ChatMessage) = rendered[message.id] ?: message.text

    fun expandTyped(text: String, message: ChatMessage? = latest) = expandTavernVariables(text) { type ->
        when (type) {
            "message" -> {
                val data = message?.let { data(it).jsonObject + frames.details[it.variableKey].orEmpty() }.orEmpty()
                val stat = frames.stat(message)
                JsonObject(if (stat == null) data else data + ("stat_data" to stat))
            }
            "chat" -> variables
            else -> frames.scopes[type]?.jsonObject ?: JsonObject(emptyMap())
        }
    }

    fun expand(text: String, message: ChatMessage? = latest) = expandTyped(values.expandReads(text), message)

    // 模型输入和剧情对白只移除成功处理的更新。正则仍然可以命中完整回复，原始消息始终保留。
    fun clean(message: ChatMessage, body: String): String {
        val blocks = frames.applied[message.variableKey] ?: return body
        return blocks.fold(body) { result, block -> result.replaceFirst(block, "") }.trim()
    }

    fun prompt(message: ChatMessage) = expandTyped(clean(message, text(message)), message)
}
