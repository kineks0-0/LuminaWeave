package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.*

private const val MergeInstruction = "将给出的各阶段摘要合成一份更短的剧情概述。保留关键转折、人物关系、物品归属和未决事项。只输出概述。"
private const val OverviewInstruction = "按时间顺序整理截至当前位置的剧情、人物变化、最新情况及尚未解决的约定。仅输出便于读者回顾的会话概述。"

internal fun MessageContext.adjacent(start: Int): IntRange? {
    val last = visible.lastOrNull { it < start && compact(it).isNotBlank() } ?: return null
    val first = visible.lastOrNull { it < last && compact(it).isNotBlank() } ?: last
    return if (first != last && compact(first).length + compact(last).length <= 800) first..last else last..last
}

internal fun MessageContext.reference(range: IntRange?): String {
    if (range == null) return ""
    val lines = range.mapNotNull { i ->
        val text = compact(i).takeIf { it.isNotBlank() } ?: return@mapNotNull null
        (if (path[i].fromUser) "用户" else "角色") + "：" + text
    }
    return if (lines.isEmpty()) "" else lines.joinToString("\n", "相邻原文（仅供理解，不计入本段）\n")
}

/** 同一轮产生的阶段、重压结果和概述都先保存在本地列表，最后一次写入。 */
internal class SummaryBatch(
    private val chat: Conversation, private val client: ChatClient, private val store: ConversationStore?,
    val history: SummaryHistory, private val model: ChatModel
) {
    private val branch = history.branch
    private val at = history.at
    private val context = history.context
    private val original = branch.summaries.toList()
    private val results = mutableListOf<MemorySummary>()
    private val service = chat.library.services.getValue(model.serviceId)
    val next get() = (results.lastOrNull()?.version ?: original.lastOrNull()?.version ?: 0) + 1

    fun add(record: MemorySummary) { results.add(record) }

    private fun checkCurrent() {
        if (branch !in chat.branches || branch.summaries.toList() != original || context.input.scripts != chat.scripts ||
            context.path.indices.any { i ->
                val current = branch.messages.getOrNull(i)
                val saved = context.path[i]
                current !== saved && (current?.id != saved.id || current.contentRevision != saved.contentRevision ||
                    current.hiddenFromPrompt != saved.hiddenFromPrompt)
            }) throw ChatFailure("原文或记忆已变化，请重新查看")
    }

    suspend fun save(): List<MemorySummary> {
        currentCoroutineContext().ensureActive()
        checkCurrent()
        if (results.isEmpty()) throw ChatFailure("没有可整理的内容")
        withContext(NonCancellable) {
            if (store?.saveSummaries(chat.id, branch.id, results) == false) throw ChatFailure("摘要保存失败，请检查本地存储")
            branch.summaries.addAll(results)
        }
        return results
    }

    private suspend fun generate(task: SummaryTask): String {
        checkCurrent()
        if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
        if (task.input.messages.isEmpty()) throw ChatFailure("没有可整理的内容")
        return task.run(client, service, chat.library.retries)
    }

    private fun MemorySummary.message() = ChatMessage(-version, 0, true, "$label\n$text")
    private suspend fun summarize(messages: List<ChatMessage>, instruction: String) =
        generate(SummaryTask(SummaryInput("", messages, listOf(PromptPart("user", instruction, "压缩指令"))), model))

    suspend fun rebuild(
        plan: RecompressionPlan, instructions: List<PromptPart>, progress: (RecompressionStatus.Running) -> Unit = {}
    ) {
        if (!plan.complete) throw ChatFailure("摘要来源不完整，无法确认重压范围")
        val replaced = mutableMapOf<Int, MemorySummary>()
        for ((index, step) in plan.steps.withIndex()) {
            val (record, read, reference) = step
            progress(RecompressionStatus.Running(step, index + 1, plan.steps.size))
            val inputs = step.inputs.map { source ->
                replaced[source.version] ?: source.takeIf { it in history.valid }
                    ?: throw ChatFailure("引用的阶段已变化，请先整理相关阶段")
            }
            val updated = if (record.kind == SummaryKind.Merge) merge(inputs) else {
                val cumulative = record.kind == SummaryKind.Cumulative
                val previous = if (cumulative) inputs.joinToString("\n") { it.text } else ""
                val earlier = if (cumulative) emptyList() else inputs.map { it.part }
                val messages = read.map { context.modelPath[it] }.filter { it.text.isNotBlank() }
                val prompts = if (cumulative && instructions.any { it.text == DefaultCompressionInstruction })
                    listOf(PromptPart("user", CumulativeCompressionInstruction, "压缩指令")) else instructions
                val task = SummaryTask(SummaryInput(previous, messages, prompts,
                    reference = context.reference(reference), earlier = earlier), model)
                val text = generate(task)
                record.copy(version = next, at = at, text = text, stale = false, manual = false,
                    baseVersion = if (cumulative) inputs.lastOrNull()?.version else null,
                    source = context.source(read), reference = reference?.takeIf { task.usedReference }?.let { context.source(it) },
                    dependencies = inputs.map { it.version }).also(::add)
            }
            replaced[record.version] = updated
        }
    }

    suspend fun merge(inputs: List<MemorySummary>): MemorySummary {
        if (inputs.size < 2 || inputs.first().start != 0 || inputs.zipWithNext().any { (a, b) -> a.covered != b.start })
            throw ChatFailure("请选择连续的早期阶段")
        val text = summarize(inputs.map { it.message() }, MergeInstruction)
        return MemorySummary(next, at, inputs.last().covered, null, text, kind = SummaryKind.Merge,
            dependencies = inputs.map { it.version }).also(::add)
    }

    suspend fun mergeIfNeeded(chatModel: ChatModel) {
        val selected = SummaryHistory(branch, context, original + results).selected
        if (selected.size < 2 || selected.zipWithNext().any { (a, b) -> a.covered != b.start } || selected.first().start != 0) return
        val budget = minOf(chatModel.inputLimit / 4, model.maxOutput)
        if (countInput(chatModel, selected.map { it.part }).total <= budget) return
        merge(if (selected.size == 2) selected else selected.dropLast(1))
    }

    suspend fun overview() {
        val inputs = mutableListOf<ChatMessage>()
        var index = 0
        fun appendUntil(end: Int) {
            while (index < end) {
                val message = context.modelPath[index++]
                if (message.text.isNotBlank()) inputs.add(message)
            }
        }
        for (record in history.selected) {
            appendUntil(record.start)
            inputs.add(record.message())
            index = record.covered
        }
        appendUntil(at)
        val text = summarize(inputs, OverviewInstruction)
        add(MemorySummary(next, at, at, null, text, source = context.source(0 until at), kind = SummaryKind.Overview,
            dependencies = history.selected.map { it.version }))
    }
}
