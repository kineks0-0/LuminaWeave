package io.github.kineks0_0.luminaweave.domain.plugin.tavern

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
    val global get() = scopes["global"]?.jsonObject
    fun stat(message: ChatMessage?) = if (message == null) initial else stats[message.variableKey]
}

internal const val GlobalResults = "luminaweave.tavern:global-results"
private const val VariablesOwner = "luminaweave.tavern:variables"
private val variableMacro = Regex(
    """\{\{(?:(?:set|add)(?:global)?var::[^{}:]+::[^{}]*|(?:(?:get|inc|dec|has|delete|flush)(?:global)?var|varexists)::[^{}:]+)\}\}""",
    RegexOption.IGNORE_CASE
)

private fun Map<String, String>.readVariable(action: String, key: String): String? = when (action) {
    "getvar" -> this[key].orEmpty()
    "hasvar", "varexists" -> containsKey(key).toString()
    else -> null
}

internal enum class VariableUsage { None, WriteOnly, Read }

internal fun String.variableUsage(): VariableUsage {
    if ("{{" !in this) return VariableUsage.None
    var usage = VariableUsage.None
    for (match in variableMacro.findAll(this)) {
        if (match.readValue(emptyMap(), emptyMap()) != null) return VariableUsage.Read
        usage = VariableUsage.WriteOnly
    }
    return usage
}

// 与 TavernReplay.render 保持一致。普通回复只执行当前版本记录的命令，开场白允许直接解析。
internal fun ChatMessage.needsStoryForDisplay(): Boolean = when {
    interrupted -> false
    fromUser -> variableUsage == VariableUsage.Read
    extension(VariablesOwner) != null -> true
    else -> parentId == 0 && variableUsage != VariableUsage.None
}

private fun MatchResult.readValue(local: Map<String, String>, globals: Map<String, String>): String? {
    val token = value.substring(2, value.length - 2)
    val op = token.substringBefore("::").lowercase()
    val source = if ("global" in op) globals else local
    return source.readVariable(op.replace("global", ""), token.substringAfter("::").trim())
}

private fun Map<String, String>.expandReads(text: String, globals: Map<String, String>): String {
    if ("{{" !in text) return text
    return variableMacro.replace(text) { it.readValue(this, globals) ?: it.value }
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
            val array = if (current.trimStart().startsWith("[")) runCatching {
                Json.parseToJsonElement(current) as? JsonArray
            }.getOrNull() else null
            if (array != null) {
                val items = JsonArray(array + if (action == "addvar") JsonPrimitive(value) else JsonPrimitive(delta.toInt()))
                this[key] = items.toString()
                typed?.remove(key)
                return if (action == "addvar") "" else items.joinToString(",") { it.variableText() }
            }
            val number = current.trim().ifEmpty { "0" }.toDoubleOrNull()
            val amount = delta.trim().ifEmpty { "0" }.toDoubleOrNull()
            if (number != null && amount != null) {
                val sum = number + amount
                this[key] = sum.toString().removeSuffix(".0")
                typed?.set(key, getValue(key).toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(sum))
                return if (action == "addvar") "" else getValue(key)
            }
            this[key] = current + delta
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

// 删除前文后移到首位的回复仍沿用已记录的命令，不能按开场白重新解析正文。
internal fun ChatMessage.keepVariableCommands(): ChatMessage {
    if (parentId != 0 || fromUser || extension(VariablesOwner) != null || "{{" !in text) return this
    return copy(extensions = extensions + (VariablesOwner to MessageExtension(contentRevision, "{}")))
}

internal fun ChatMessage.withVariableCommands(): ChatMessage {
    if (fromUser || interrupted || "{{" !in text) return this
    val commands = variableCommands()
    if (commands.isEmpty()) return this
    val data = MessageExtension(contentRevision, commands.toString())
    return copy(extensions = extensions + (VariablesOwner to data))
}

// 同一消息可被多个分支共享。网页操作只归属于点击时的分支及此后从这里分出的路径。
internal const val TavernPagePrefix = "luminaweave.tavern:page:"
internal fun tavernPageOwner(branch: Int) = "$TavernPagePrefix$branch"
internal val ChatMessage.variableKey get() = "$id:$contentRevision"

private fun JsonElement.variableText() = if (this is JsonPrimitive) content else toString()

/** 只沿给定路径读取已完成的回复。历史正文按当时的值展开，当前值供状态栏和下一轮提示词使用。 */
internal class TavernReplay(val path: List<ChatMessage>, val branch: Int, val global: JsonObject?) {
    val latest = path.lastOrNull { !it.interrupted && !it.hiddenFromPrompt }
    val globals = global.orEmpty().mapValues { it.value.variableText() }.toMutableMap()
    private val globalTypes = global.orEmpty().toMutableMap()
    val pendingGlobals = mutableListOf<Triple<ChatMessage, MessageExtension, JsonObject>>()
    private val typed = mutableMapOf<String, JsonElement>()
    private val updates = mutableMapOf<String, String>()
    fun update(message: ChatMessage) = updates[message.variableKey]
    var metadata = JsonObject(emptyMap())
        private set
    val books = mutableMapOf<String, JsonArray>()
    private val messageData = mutableMapOf<String, JsonElement>()
    fun data(message: ChatMessage) = messageData[message.tavernDataKey] ?: JsonObject(emptyMap())
    val variables get() = JsonObject(values.mapValues { (key, value) -> typed[key] ?: JsonPrimitive(value) })

    private val rendered = mutableMapOf<Int, String>()
    val values: Map<String, String> = buildMap {
        val owner = tavernPageOwner(branch)
        for (message in path) {
            if (message.interrupted) continue
            render(message)
            val patch = message.jsonExtension(owner) ?: continue
            patch["analysis"]?.jsonPrimitive?.contentOrNull?.let { updates[message.variableKey] = it }
            patch["metadata"]?.let { metadata = it.jsonObject }
            patch["books"]?.jsonObject?.forEach { (id, entries) -> books[id] = entries.jsonArray }
            messageData.putAll(patch["messages"]?.jsonObject.orEmpty())
            for ((key, value) in patch["chat"]?.jsonObject.orEmpty()) {
                if (value == JsonNull) {
                    remove(key)
                    typed.remove(key)
                } else {
                    this[key] = value.variableText()
                    typed[key] = value
                }
            }
        }
    }

    private fun MutableMap<String, String>.render(message: ChatMessage) {
        if (message.fromUser) {
            val text = expandReads(message.text, globals)
            if (text != message.text) rendered[message.id] = text
            return
        }
        val commands = message.jsonExtension(VariablesOwner)
            ?: if (message.parentId == 0) message.variableCommands() else return
        if (commands.isEmpty()) return
        val saved = message.jsonExtension(GlobalResults)
        val results = mutableMapOf<String, JsonElement>()
        var start = 0
        rendered[message.id] = buildString {
            for ((offset, item) in commands) {
                val token = item.jsonPrimitive.content
                val index = offset.toInt()
                append(message.text, start, index)
                val command = token.substring(2, token.length - 2)
                val op = command.substringBefore("::").lowercase()
                if ("globalvar" in op) {
                    val value = saved?.get(offset)?.jsonPrimitive?.content ?: globals.applyVariable(
                        op.replace("global", "") + "::" + command.substringAfter("::"), globalTypes
                    ) ?: token
                    if (saved == null && op !in setOf("getglobalvar", "hasglobalvar")) results[offset] = JsonPrimitive(value)
                    append(value)
                } else append(applyVariable(command, typed) ?: token)
                start = index + token.length
            }
            append(message.text, start, message.text.length)
        }.trim()
        if (results.isNotEmpty()) {
            val marker = MessageExtension(message.contentRevision, JsonObject(results).toString())
            val data = JsonObject(globals.mapValues { (key, value) -> globalTypes[key] ?: JsonPrimitive(value) })
            pendingGlobals.add(Triple(message, marker, data))
        }
    }

    fun text(message: ChatMessage) = rendered[message.id] ?: message.text
}

// 提示词保留生成计划时的楼层状态。只更新 MVU 数据时，正文和变量命令复用同一次回放。
internal class TavernStory(private val replay: TavernReplay, private val frames: TavernFrames) {
    constructor(path: List<ChatMessage>, branch: Int = 0, frames: TavernFrames = TavernFrames()) :
        this(TavernReplay(path, branch, frames.global), frames)

    val values get() = replay.values
    val globals get() = replay.globals
    val books get() = replay.books
    val metadata get() = replay.metadata
    val pendingGlobals get() = replay.pendingGlobals
    fun data(message: ChatMessage) = replay.data(message)
    fun update(message: ChatMessage) = replay.update(message)
    fun text(message: ChatMessage) = replay.text(message)

    fun expandTyped(text: String, message: ChatMessage? = replay.latest) = expandTavernVariables(text) { type ->
        when (type) {
            "message" -> {
                val data = message?.let { data(it).jsonObject + frames.details[it.variableKey].orEmpty() }.orEmpty()
                val stat = frames.stat(message)
                JsonObject(if (stat == null) data else data + ("stat_data" to stat))
            }
            "chat" -> replay.variables
            else -> frames.scopes[type]?.jsonObject ?: JsonObject(emptyMap())
        }
    }

    fun expand(text: String, message: ChatMessage? = replay.latest) = expandTyped(values.expandReads(text, globals), message)

    // 模型输入和剧情对白只移除成功处理的更新。正则仍然可以命中完整回复，原始消息始终保留。
    fun clean(message: ChatMessage, body: String): String {
        val blocks = frames.applied[message.variableKey] ?: return body
        return blocks.fold(body) { result, block -> result.replaceFirst(block, "") }.trim()
    }

    fun prompt(message: ChatMessage) = expandTyped(clean(message, text(message)), message)
}
