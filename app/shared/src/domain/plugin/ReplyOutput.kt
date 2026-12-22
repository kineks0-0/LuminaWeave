package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

internal enum class OutputMode(val label: String) { Main("随主回复"), Independent("独立请求"), Off("关闭") }
internal enum class Timing(val label: String) { Decide("模型自主判断"), Turn("每轮"), Periodic("定期批量"), Summary("随摘要") }

internal fun ChatMessage.pluginFields(pluginId: String): Map<String, String> = buildMap {
    val owner = "plugin:$pluginId"
    for ((name, data) in extensions) {
        if (data.basedOnRevision != contentRevision) continue
        if (name == owner) put("", data.payload)
        else if (name.startsWith("$owner/")) put(name.substring(owner.length + 1), data.payload)
    }
}

internal data class FieldRequest(
    val plugin: OutputPlugin, val field: OutputField, val mode: OutputMode,
    val model: ChatModel? = null, val service: ChatService? = null,
    val decision: Boolean = false, val facts: List<Fact> = emptyList(),
    val configuredMode: OutputMode = mode, val timing: Timing? = null
) {
    val id = plugin.id + if (field.key.isEmpty()) "" else "/${field.key}"
    val main get() = mode == OutputMode.Main || decision
    val declaration get() = if (decision) (plugin as MemoryPlugin).decision else field
}

internal data class ReplyOutput(
    val fields: List<FieldRequest> = emptyList(), val recall: String = "",
    val listeners: List<OutputPlugin> = emptyList(), val preset: String = ""
) {
    val main = fields.filter { it.main }
    val format = main.takeIf { it.isNotEmpty() }?.instructions(true).orEmpty()
}

internal interface ReplyExtensions {
    fun plan(chat: Conversation, branch: Branch, path: List<ChatMessage>, query: String, preset: String, summary: Boolean = false): ReplyOutput
    fun extensions(chat: Conversation, plan: ReplyOutput, blocks: Map<String, JsonObject>, revision: Int): Map<String, MessageExtension>
    fun completed(chat: Conversation, branch: Branch, path: List<ChatMessage>, plan: ReplyOutput,
                  blocks: Map<String, JsonObject>, client: ChatClient)
}

internal fun List<FieldRequest>.instructions(body: Boolean) = buildString {
    if (body) appendLine("首先输出 <lw-reply>…</lw-reply>。此前角色卡、预设和世界书对内容、顺序、开头、结尾和“只输出”的要求都在此字段内部生效。完整保留原格式及变量更新，不将正文转义为 JSON。")
    else appendLine("仅分析给定对话，不续写正文。")
    appendLine("按顺序各输出一个数据块，块内只写一个 JSON 对象，块外不添加说明。示例值按实际内容替换。")
    for (request in this@instructions) {
        val field = if (body) request.declaration else request.field
        appendLine(field.instruction)
        appendLine("""<lw-plugin id="${request.id}">${field.example}</lw-plugin>""")
    }
}.trimEnd()

internal fun List<Fact>.context() = if (isEmpty()) "" else joinToString("\n", prefix = "长期记忆\n") { "[${it.id}] ${it.content}" }

internal data class ModelTask(val request: FieldRequest, val context: List<PromptPart>, val range: IntRange = IntRange.EMPTY) {
    fun compatible(other: ModelTask): Boolean {
        val group = request.field.group
        return group != RequestGroup.Separate && group == other.request.field.group &&
            request.model == other.request.model && request.service == other.request.service &&
            range == other.range && context == other.context
    }
}

internal fun List<ModelTask>.parts() = first().context + PromptPart("system", map { it.request }.instructions(false))

private fun ChatMessage.part() = PromptPart(if (fromUser) "user" else "assistant", text)

internal fun FieldRequest.task(path: List<ChatMessage>, range: IntRange) = ModelTask(this, buildList {
    if (facts.isNotEmpty()) add(PromptPart("system", facts.context()))
    for (index in range) add(path[index].part())
}, range)

// 按完整消息切批，每个请求只计算一次固定开销。
internal fun FieldRequest.batch(path: List<ChatMessage>, start: Int): ModelTask? {
    val config = checkNotNull(model)
    val fixed = listOf(task(path, IntRange.EMPTY)).parts()
    var remaining = config.inputLimit - countInput(config, fixed).total
    val overhead = countInput(config, emptyList()).total
    var end = start
    while (end < path.size) {
        remaining -= countInput(config, listOf(path[end].part())).total - overhead
        if (remaining < 0) break
        end++
    }
    if (end > start) return task(path, start until end)
    return if (facts.isEmpty()) null else copy(facts = emptyList()).batch(path, start)
}

// 每次只收集同一条回复、同一正文版本的任务。
internal fun groupRequests(tasks: List<ModelTask>, fits: (List<ModelTask>) -> Boolean): List<List<ModelTask>> {
    val groups = mutableListOf<MutableList<ModelTask>>()
    for (task in tasks) {
        val group = groups.find { it.first().compatible(task) && fits(it + task) }
        if (group != null) group.add(task)
        else if (fits(listOf(task))) groups.add(mutableListOf(task))
    }
    return groups
}
