package io.github.kineks0_0.luminaweave.domain.summary

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ConversationStore
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.plugin.context
import io.github.kineks0_0.luminaweave.domain.chat.messageContext
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.chat.allows
import io.github.kineks0_0.luminaweave.domain.chat.source
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import kotlinx.coroutines.*

internal class Compression(val at: Int, val covered: Int, val base: MemorySummary?, val task: SummaryTask, val endpoint: String) {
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

    fun active(branch: Branch, at: Int, turn: String = ""): MemorySummary? {
        val latest = branch.summaryAt(at) ?: return null
        val context = chat.messageContext(branch.messages.take(at), branch, turn)
        return latest.takeIf { context.allows(it.source ?: MemorySource(0 until it.covered)) }
    }

    fun compress(
        scope: CoroutineScope, branch: Branch, at: Int, covered: Int, base: MemorySummary?,
        config: ChatModel, useChat: Boolean = false
    ): Deferred<Boolean> {
        val previous = branch.compression
        if (previous != null && previous.error == null) return previous.result
        val start = base?.covered ?: 0
        val service = library.services.getValue(config.serviceId)
        val preset = chat.preset
        val settings = library.settingsFor(preset).compression
        val path = branch.messages.take(at)
        val user = library.name(library.persona(chat, path, branch))
        val context = chat.messageContext(path, branch)
        val story = context.input.story
        val instructions = settings.instructions { expandNames(story?.expand(it) ?: it, chat.role.title, user) }
        val source = path.subList(start, covered)
        val positions = source.indices.filter { context.compact(start + it).isNotBlank() }
        if (positions.isEmpty()) return CompletableDeferred(false)
        val messages = positions.map { context.modelPath[start + it] }
        val scopeKey = RequestScope(branch.id, preset.id, service.endpoint, config)
        val snapshot = chat.lastRequest?.takeIf { settings.useSnapshot && it.scope == scopeKey }
            ?.forCompression(path, base, covered, render = context::compact) {
                chat.promptPlan(path.take(covered), "", branch).compose().parts
            }.orEmpty()
        val output = chat.replyExtensions?.plan(chat, branch, path.take(covered), "", preset.id, summary = true)
        val extract = output?.main?.isNotEmpty() == true && instructions.isNotEmpty()
        val prompts = if (extract) {
            val extra = checkNotNull(output)
            val facts = extra.main.flatMap { it.facts }.context()
            instructions + PromptPart("system", listOf(facts, extra.format).filter { it.isNotBlank() }.joinToString("\n"))
        } else instructions
        val input = SummaryInput(base?.text.orEmpty(), messages, prompts, snapshot, extract)
        val task = when {
            previous == null || (!useChat && previous.endpoint != service.endpoint) -> SummaryTask(input, config)
            previous.task.model.matchesExceptThinking(config) && previous.task.input == input -> previous.task
            useChat && previous.task.input.copy(snapshot = snapshot) == input -> previous.task.continueWith(config, input)
            else -> SummaryTask(input, config)
        }
        val work = Compression(at, covered, base, task, service.endpoint)
        val retries = library.retries
        work.result = scope.async(start = CoroutineStart.LAZY) {
            try {
                if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
                val text = task.run(client, service, retries)
                ensureActive()
                if (source != branch.messages.subList(start, covered)) throw ChatFailure("原文已修改，请重新压缩")
                if (!append(branch, at, covered, base?.version, text, context.source(0 until covered))) throw ChatFailure("摘要保存失败，请检查本地存储")
                if (output != null && output.fields.isNotEmpty()) {
                    if (output.fields.any { it.mode == OutputMode.Independent }) {
                        val separate = output.copy(fields = output.fields.filter { it.mode == OutputMode.Independent }
                            .map { it.copy(field = it.field.copy(history = source.size)) })
                        chat.replyExtensions.completed(chat, branch, path.take(covered), separate, emptyMap(), client)
                    }
                    for ((end, blocks) in task.extracted) {
                        chat.replyExtensions.completed(chat, branch, path.take(start + positions[end - 1] + 1),
                            output.copy(fields = output.main), blocks, client)
                    }
                }
                branch.compression = null
                true
            } catch (e: ChatFailure) {
                work.error = e.hint
                false
            }
        }
        branch.compression = work
        chat.trackModelTask(work.result)
        work.result.start()
        return work.result
    }

    fun retry(scope: CoroutineScope, branch: Branch, useChat: Boolean) {
        val work = branch.compression ?: return
        val config = (if (useChat) chatModel else model) ?: return
        compress(scope, branch, work.at, work.covered, work.base, config, useChat)
    }

    suspend fun edit(branch: Branch, at: Int, current: MemorySummary, text: String): Boolean {
        if (text.isBlank() || current != branch.summaryAt(at) || branch.compression?.result?.isActive == true) return false
        val saved = append(branch, at, current.covered, current.baseVersion, text.trim(), current.source)
        if (saved) branch.compression = null
        return saved
    }

    private suspend fun append(branch: Branch, at: Int, covered: Int, base: Int?, text: String, source: MemorySource?): Boolean {
        val version = (branch.summaries.lastOrNull()?.version ?: 0) + 1
        val record = MemorySummary(version, at, covered, base, text, source = source)
        if (store?.saveSummary(chat.id, branch.id, record) == false) return false
        branch.summaries.add(record)
        return true
    }
}
