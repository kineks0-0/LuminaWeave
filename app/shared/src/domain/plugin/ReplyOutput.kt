package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

internal enum class OutputMode(val label: String) { Main("随主回复"), Independent("独立请求"), Off("关闭") }
internal enum class Timing(val label: String) { Decide("按需记录"), Turn("每轮"), Periodic("定期批量"), Summary("随摘要") }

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
    val configuredMode: OutputMode = mode, val timing: Timing? = null,
    val separateJudge: Boolean = false, val reminder: String = "", val memorySequence: Int? = null
) {
    val id = plugin.id + if (field.key.isEmpty()) "" else "/${field.key}"
    val main get() = !separateJudge && (mode == OutputMode.Main || decision)
    val declaration get() = if (decision) (plugin as MemoryPlugin).decision else field
}

internal data class ReplyOutput(
    val fields: List<FieldRequest> = emptyList(), val recalled: List<Fact> = emptyList(),
    val listeners: List<OutputPlugin> = emptyList(), val preset: String = "",
    val summaryRange: IntRange? = null, val excerpts: List<String> = emptyList()
) {
    val recall = recalled.context()
    val main = fields.filter { it.main }
    val format = main.takeIf { it.isNotEmpty() }?.instructions(true).orEmpty()
}

internal data class RecallItem(
    val title: String, val content: String, val reason: String, val origin: String, val source: Int,
    val id: String? = null
)

/** 仅供本地试问收集。未通过来源过滤的条目不会进入这份记录。 */
internal class RecallTrace {
    val candidates = mutableMapOf<String, RecallItem>()
    val inHistory = mutableMapOf<String, String>()
    val excerpts = mutableMapOf<String, RecallItem>()
    var uncovered = 0
}

internal interface ReplyExtensions {
    fun memorySources(chat: Conversation, context: MessageContext): List<MemorySource>
    fun lookup(chat: Conversation, branch: Branch, path: List<ChatMessage>, terms: Set<String>, turn: String = ""): List<Fact>
    fun plan(chat: Conversation, branch: Branch, path: List<ChatMessage>, query: String, preset: String,
             summary: Boolean = false, assistance: ChatAssistance? = null, includeUI: Boolean = false,
             history: SummaryHistory? = null, trace: RecallTrace? = null): ReplyOutput
    fun extensions(chat: Conversation, plan: ReplyOutput, blocks: Map<String, JsonObject>, revision: Int): Map<String, MessageExtension>
    fun completed(chat: Conversation, branch: Branch, path: List<ChatMessage>, plan: ReplyOutput,
                  blocks: Map<String, JsonObject>, client: ChatClient)
}

internal fun List<FieldRequest>.instructions(body: Boolean) = buildString {
    val summary = body && this@instructions.any { it.timing == Timing.Summary }
    fun FieldRequest.output() = if (body) declaration else field
    fun FieldRequest.instruction(): String {
        val text = output().instruction
        if (plugin !is MemoryPlugin || body && decision) return text
        val hint = plugin.writeHint(facts)
        return if (hint.isBlank()) text else "$text\n$hint"
    }
    fun FieldRequest.tag() = """<lw-plugin id="$id">"""
    val tags = mutableListOf<String>()
    if (!body && this@instructions.size == 1) {
        val request = this@instructions.single()
        appendLine("仅分析给定对话，按示例输出一个数据块。")
        appendLine("1. ${request.tag()}：${request.field.structure}")
        appendLine(request.instruction())
        if (request.reminder.isNotBlank()) appendLine("待核实：${request.reminder}")
        appendLine("完整输出示例")
        append("${request.tag()}${request.field.example}</lw-plugin>")
        return@buildString
    }
    if (!body) appendLine("仅分析给定对话，直接输出插件数据，不续写或复述正文。")
    appendLine("## 格式要求")
    appendLine()
    if (body) {
        tags.add("<lw-reply>")
        val content = if (summary) "按前文压缩指令生成摘要" else "按前文要求生成完整回复"
        appendLine("1. <lw-reply>：${content}，原样写在 <lw-reply> 和 </lw-reply> 之间。前文对格式、顺序、开头、结尾的要求，包括“只输出…”等限制，都只适用于标签内的内容。保留原有标记和变量更新，无需额外转义。在 </lw-reply> 后另起一行输出插件数据。")
    }
    for (request in this@instructions) {
        val tag = request.tag()
        tags.add(tag)
        val structure = request.output().structure.ifBlank { "按完整输出示例中的结构填写 JSON 对象。" }
        appendLine("${tags.size}. $tag：$structure")
    }
    appendLine("${tags.size + 1}. 按下列顺序为每个 ID 输出一个插件数据块，块内只写一个合法的 JSON 对象。标签外不要添加解释或代码围栏。")
    for (request in this@instructions) {
        appendLine("   - ${request.id}：${request.instruction()}")
        if (summary && request.plugin is MemoryPlugin) appendLine("     记忆操作只依据本批新剧情，已有摘要和相邻原文仅供理解。")
        if (request.reminder.isNotBlank()) appendLine("     结合实际回复核实，尚未确认的内容不要记录。${request.reminder}")
    }
    appendLine("${tags.size + 2}. 本轮必须依次输出 ${tags.joinToString("、")} 标签的内容，每个标签恰好一次。")
    appendLine()
    appendLine("完整输出示例（保留标签和 ID，按本轮内容填写，勿复制示例情节或本行标题）")
    if (body) {
        val example = when {
            summary -> "小林在车站把展票给了我，我们约好周五去看展。"
            this@instructions.any { it.decision } -> "她在门口停下脚步，轻声问：“要进去看看吗？”"
            this@instructions.any { it.plugin is MemoryPlugin } -> "小林在车站把展票递给我。“说好了，周五一起去看展。”"
            else -> "她在门口停下脚步。“说好了，周六一起看烟花。”"
        }
        appendLine("<lw-reply>$example</lw-reply>")
    }
    for (request in this@instructions) appendLine("${request.tag()}${request.output().example}</lw-plugin>")
}.trimEnd()

internal fun List<Fact>.context() = if (isEmpty()) "" else joinToString("\n", prefix = "长期记忆\n") {
    val address = listOfNotNull(it.table, it.path.ifBlank { null }).joinToString(" ")
    "[${it.id}] " + (if (address.isBlank()) "" else "$address ") + it.content
}

internal data class ModelTask(val request: FieldRequest, val context: List<PromptPart>, val range: IntRange = IntRange.EMPTY) {
    fun compatible(other: ModelTask): Boolean {
        val group = request.field.group
        return group != RequestGroup.Separate && group == other.request.field.group &&
            request.model == other.request.model && request.service == other.request.service &&
            range == other.range && context == other.context && request.facts == other.request.facts
    }
}

internal fun List<ModelTask>.parts(): List<PromptPart> {
    val task = first()
    val instructions = map { it.request }.instructions(false)
    return buildList {
        if (task.request.facts.isNotEmpty()) add(PromptPart("system", task.request.facts.context()))
        addAll(task.context)
        add(PromptPart("system", instructions))
    }
}

private fun ChatMessage.part() = if (hiddenFromPrompt || text.isBlank()) null else PromptPart(if (fromUser) "user" else "assistant", text)

internal fun FieldRequest.task(path: List<ChatMessage>, range: IntRange) =
    ModelTask(this, range.mapNotNull { path[it].part() }, range)

// 先按完整消息切批。若连一条都放不下，保留原本去掉召回后能发送的范围，避免多发一批。
internal fun FieldRequest.batch(path: List<ChatMessage>, start: Int): ModelTask? {
    val config = checkNotNull(model)
    val overhead = countInput(config, emptyList()).total
    fun FieldRequest.endIndex(): Int {
        val fixed = listOf(task(path, IntRange.EMPTY)).parts()
        var remaining = config.inputLimit - countInput(config, fixed).total
        var end = start
        for (index in start until path.size) {
            val part = path[index].part() ?: continue
            remaining -= countInput(config, listOf(part)).total - overhead
            if (remaining < 0) break
            end = index + 1
        }
        return end
    }
    val end = endIndex()
    if (end > start) return task(path, start until end)
    if (facts.isEmpty()) return null
    val withoutFacts = copy(facts = emptyList()).endIndex()
    if (withoutFacts == start) return null
    return task(path, start until withoutFacts).trimFacts()
}

// 召回结果按相关性排列。保留能放下的完整记录，写入时可用的 ID 与实际发送的记录一致。
private fun ModelTask.trimFacts(): ModelTask? {
    if (request.facts.isEmpty()) return null
    val config = checkNotNull(request.model)
    val remaining = config.inputLimit - countInput(config, context).total + countInput(config, emptyList()).total
    fun fits(facts: List<Fact>): Boolean {
        val fixed = copy(request = request.copy(facts = facts), context = emptyList())
        return countInput(config, listOf(fixed).parts()).total <= remaining
    }
    if (!fits(emptyList())) return null
    var kept = emptyList<Fact>()
    for (fact in request.facts) {
        val candidate = kept + fact
        if (fits(candidate)) kept = candidate
    }
    return copy(request = request.copy(facts = kept))
}

// 每次只收集同一条回复、同一正文版本的任务。
internal fun groupRequests(tasks: List<ModelTask>, fits: (List<ModelTask>) -> Boolean): List<List<ModelTask>> {
    val groups = mutableListOf<MutableList<ModelTask>>()
    for (task in tasks) {
        val group = groups.find { it.first().compatible(task) && fits(it + task) }
        if (group != null) group.add(task)
        else if (fits(listOf(task))) groups.add(mutableListOf(task))
        else {
            val trimmed = task.trimFacts() ?: continue
            if (fits(listOf(trimmed))) groups.add(mutableListOf(trimmed))
        }
    }
    return groups
}
