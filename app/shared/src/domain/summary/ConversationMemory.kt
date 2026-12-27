package io.github.kineks0_0.luminaweave.domain.summary

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.plugin.context
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import kotlinx.coroutines.*

internal class Compression(val at: Int, val covered: Int, val base: MemorySummary?, val task: SummaryTask, val endpoint: String, val turn: String) {
    var error by mutableStateOf<String?>(null)
    lateinit var result: Deferred<Boolean>
}

/** 每个分支独立执行。任务保留发起位置，切换分支不会改变写入目标。 */
internal class ConversationMemory(
    private val chat: Conversation,
    private val client: ChatClient,
    private val store: ConversationStore?
) {
    val messages = MessageSummaries(chat, client)
    private val library = chat.library
    val chatModel get() = library.textModel(library.models[chat.id])
    val model get() = library.fastModel(chat.id, library.summaryModel)

    fun history(branch: Branch = chat.active, path: List<ChatMessage> = chat.messages, turn: String = "") =
        SummaryHistory(branch, chat.messageContext(path, branch, turn))

    fun active(branch: Branch, at: Int, turn: String = ""): MemorySummary? =
        if (branch.summaries.isEmpty()) null else history(branch, branch.messages.take(at), turn).selected.lastOrNull()

    private fun instructions(history: SummaryHistory): List<PromptPart> {
        val user = library.name(library.persona(chat, history.context.path, history.branch))
        val story = history.context.input.story
        return library.settingsFor(chat.preset).compression.instructions {
            expandNames(story?.expand(it) ?: it, chat.role.title, user)
        }
    }

    fun compress(
        scope: CoroutineScope, branch: Branch, at: Int, covered: Int, base: MemorySummary?,
        config: ChatModel, useChat: Boolean = false, turn: String = ""
    ): Deferred<Boolean> {
        val previous = branch.compression
        if (previous != null && previous.error == null) return previous.result
        val service = library.services.getValue(config.serviceId)
        val preset = chat.preset
        val settings = library.settingsFor(preset).compression
        val path = branch.messages.take(at)
        val history = history(branch, path, turn)
        val context = history.context
        val instructions = instructions(history)
        val active = history.selected.lastOrNull()
        if (active != base && previous == null) return CompletableDeferred(false)
        val end = active?.covered ?: 0
        if (covered <= end || covered > at) return CompletableDeferred(false)
        val priorEnd = history.current.filter { it.kind != SummaryKind.Overview }.maxOfOrNull { it.covered } ?: 0
        val output = if (covered <= priorEnd) null else
            chat.replyExtensions?.plan(chat, branch, path.take(covered), "", preset.id, summary = true, history = history)
        // 正文编辑后可以连同后续原文一起整理。存在独立阶段或随摘要提取时，维持原先的阶段分界。
        val start = if (output?.fields.isNullOrEmpty() && history.pending.all { it.stale }) end else priorEnd
        val invalid = history.pending.filter { it.covered <= start }.mapTo(mutableSetOf()) { it.version }
        val positions = (start until covered).filter { context.compact(it).isNotBlank() }
        if (positions.isEmpty() && invalid.isEmpty()) return CompletableDeferred(false)
        val messages = positions.map { context.modelPath[it] }
        val scopeKey = RequestScope(branch.id, preset.id, service.endpoint, config)
        val snapshot = chat.lastRequest?.takeIf { request ->
            invalid.isEmpty() && settings.useSnapshot && request.scope == scopeKey &&
                request.parts.filter { it.purpose == PromptPurpose.Summary } == history.selected.map { it.part }
        }?.forCompression(path, active, covered, render = context::compact) {
            chat.promptPlan(path.take(covered), "", branch).compose().parts
        }.orEmpty()
        // 旧预设可继续要求累计摘要。未修改的内置预设按阶段追加。
        val cumulative = instructions.any { it.source == "压缩指令" && it.text != DefaultCompressionInstruction }
        val prior = if (cumulative) history.selected.joinToString("\n") { it.text } else ""
        val reference = context.adjacent(start)
        val extract = output?.main?.isNotEmpty() == true && instructions.isNotEmpty()
        val prompts = if (extract) {
            val extra = checkNotNull(output)
            val facts = extra.main.flatMap { it.facts }.context()
            instructions + PromptPart("system", listOf(facts, extra.format).filter { it.isNotBlank() }.joinToString("\n"))
        } else instructions
        val input = SummaryInput(prior, messages, prompts, snapshot, extract, context.reference(reference))
        val task = when {
            previous == null || (!useChat && previous.endpoint != service.endpoint) -> SummaryTask(input, config)
            previous.task.model.matchesExceptThinking(config) && previous.task.input == input -> previous.task
            useChat && previous.task.input.copy(snapshot = snapshot) == input -> previous.task.continueWith(config, input)
            else -> SummaryTask(input, config)
        }
        val work = Compression(at, covered, active, task, service.endpoint, turn)
        val batch = SummaryBatch(chat, client, store, history, config)
        val retries = library.retries
        work.result = scope.async(start = CoroutineStart.LAZY) {
            try {
                if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
                if (invalid.isNotEmpty()) batch.rebuild(history.plan(invalid), instructions)
                if (messages.isNotEmpty()) {
                    val text = task.run(client, service, retries)
                    ensureActive()
                    val dependencies = if (cumulative || task.usedSnapshot) history.selected.map { it.version } else emptyList()
                    batch.add(MemorySummary(batch.next, at, covered, if (cumulative) active?.version else null, text,
                        source = context.source(start until covered), kind = if (cumulative) SummaryKind.Cumulative else SummaryKind.Stage,
                        reference = reference?.takeIf { task.usedReference }?.let { context.source(it) }, dependencies = dependencies))
                }
                batch.mergeIfNeeded(chatModel ?: config)
                batch.save()
                if (messages.isNotEmpty() && output != null && output.fields.isNotEmpty()) {
                    if (output.fields.any { it.mode == OutputMode.Independent }) {
                        val separate = output.copy(fields = output.fields.filter { it.mode == OutputMode.Independent },
                            listeners = emptyList(), summaryRange = start until covered)
                        chat.replyExtensions?.completed(chat, branch, path, separate, emptyMap(), client)
                    }
                    for ((range, blocks) in task.extracted) {
                        val selected = positions[range.first]..positions[range.last]
                        chat.replyExtensions?.completed(chat, branch, path,
                            output.copy(fields = output.main, listeners = emptyList(), summaryRange = selected), blocks, client)
                    }
                }
                branch.compression = null
                true
            } catch (e: ChatFailure) {
                work.error = e.hint
                false
            } catch (e: CancellationException) {
                if (branch.compression === work) branch.compression = null
                throw e
            }
        }
        branch.memoryError = null
        branch.recompression = null
        branch.compression = work
        chat.trackModelTask(work.result)
        work.result.start()
        return work.result
    }

    fun retry(scope: CoroutineScope, branch: Branch, useChat: Boolean) {
        val work = branch.compression ?: return
        val config = (if (useChat) chatModel else model) ?: return
        compress(scope, branch, work.at, work.covered, work.base, config, useChat, work.turn)
    }

    private suspend fun organize(
        branch: Branch, at: Int, plan: RecompressionPlan? = null, action: suspend SummaryBatch.() -> Unit
    ): Boolean = coroutineScope {
        val config = model ?: return@coroutineScope false
        if (branch.organizing != null || branch.compression?.result?.isActive == true) return@coroutineScope false
        branch.memoryError = null
        branch.recompression = null
        branch.organizing = coroutineContext.job
        chat.trackModelTask(coroutineContext.job)
        try {
            val batch = SummaryBatch(chat, client, store, history(branch, branch.messages.take(at)), config)
            batch.action()
            val saved = batch.save()
            if (plan != null) branch.recompression = RecompressionStatus.Done(plan.steps.map { it.record }, saved)
            true
        } catch (e: ChatFailure) {
            branch.memoryError = e.hint
            if (plan != null) branch.recompression = RecompressionStatus.Failed(e.hint)
            false
        } catch (e: CancellationException) {
            if (plan != null) branch.recompression = RecompressionStatus.Cancelled
            throw e
        } finally {
            branch.organizing = null
        }
    }

    suspend fun recompress(plan: RecompressionPlan) = organize(plan.branch, plan.at, plan) {
        if (plan.at != plan.branch.messages.size || plan != history.plan(plan.versions))
            throw ChatFailure("原文或摘要已变化，请重新确认范围")
        rebuild(plan, instructions(history)) { plan.branch.recompression = it }
    }

    suspend fun merge(branch: Branch, at: Int, count: Int) = organize(branch, at) {
        merge(history.selected.take(count))
    }

    suspend fun generateOverview(branch: Branch, at: Int) = organize(branch, at) { overview() }

    suspend fun edit(branch: Branch, at: Int, current: MemorySummary, text: String): Boolean {
        if (text.isBlank() || branch.organizing != null || branch.compression?.result?.isActive == true) return false
        val history = history(branch, branch.messages.take(at))
        if (current !in history.valid) return false
        val record = current.copy(version = (branch.summaries.lastOrNull()?.version ?: 0) + 1, at = at, text = text.trim(), manual = true)
        if (store?.saveSummary(chat.id, branch.id, record) == false) return false
        branch.summaries.add(record)
        branch.compression = null
        return true
    }
}
