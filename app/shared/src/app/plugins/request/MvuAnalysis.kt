package io.github.kineks0_0.luminaweave.app.plugins.request

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.plugins.MvuSyntax
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal suspend fun <T : Any> requestMvu(options: MvuOptions, request: suspend () -> T): T {
    suspend fun attempt() = try {
        Result.success(request())
    } catch (e: ChatFailure) {
        Result.failure<T>(e)
    }
    val count = options.attempts.coerceIn(1, 8)
    val sequential = when (options.strategy) {
        RequestStrategy.Serial -> count
        RequestStrategy.Fallback -> 1
        RequestStrategy.Parallel -> 0
    }
    repeat(sequential) { i ->
        val result = attempt()
        if (result.isSuccess || i + 1 == count) return result.getOrThrow()
    }
    return coroutineScope {
        val results = Channel<Result<T>>(count)
        val jobs = List(count - sequential) { launch { results.send(attempt()) } }
        try {
            repeat(jobs.size - 1) { results.receive().getOrNull()?.let { return@coroutineScope it } }
            results.receive().getOrThrow()
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}

private fun ChatMessage.page(branch: Branch) = extension(tavernPageOwner(branch.id))
    ?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())

internal class MvuAnalysis(
    private val state: AppState, private val scope: CoroutineScope, private val client: ChatClient
) {
    val storage get() = state.plugins.native.storage(MvuPlugin.id)
    fun canUndo(branch: Branch) = branch.messages.lastOrNull()?.page(branch)?.containsKey("beforeRepair") == true

    fun completed(chat: Conversation, branch: Branch, message: ChatMessage) {
        if (!chat.separateMvu || message.parentId == 0 || message.interrupted) return
        val options = storage.mvuOptions(chat.preset.id)
        val matches = try { options.automatic(message.text) } catch (_: IllegalArgumentException) {
            branch.analysisError = "自动解析的触发正则无效"
            return
        }
        if (matches) start(chat, branch)
    }

    fun start(chat: Conversation, branch: Branch = chat.active, correction: String? = null) {
        val target = branch.messages.lastOrNull() ?: return
        if (!chat.separateMvu || target.fromUser || target.parentId == 0 || target.interrupted || target.hiddenFromPrompt ||
            target.extension(StoppedReply) != null || chat.generatingBranch === branch || branch.analysis != null) return
        val preset = chat.preset.id
        val options = storage.mvuOptions(preset)
        branch.analysisPreview = null
        run(chat, branch) {
            val model = chat.library.fastModel(chat.id, options.model.ifBlank { null })
                ?: throw ChatFailure("请选择可用的变量解析模型")
            val service = chat.library.services[model.serviceId] ?: throw ChatFailure("请重新选择变量解析模型")
            if (service.needsKey) throw ChatFailure("请在模型设置中填写 API 密钥")
            state.tavern.sync(chat, branch)
            val path = branch.messages.toList()
            if (!branch.matchesMvuTarget(target)) throw ChatFailure("回复已变更")
            val before = branch.tavernFrames.stat(target)
            val parts = buildParts(chat, branch, path, options, correction, model)
            if (withContext(Dispatchers.Default) { countInput(model, parts).total } > model.inputLimit) {
                throw ChatFailure("变量解析输入超限，请减少历史消息数", overLimit = true)
            }
            val preview = requestMvu(options) {
                val output = client.forTask("MVU 分析").mvu(service, model, parts, options.format)
                val updates = MvuSyntax.use { blocks(output) }
                if (updates.isEmpty()) throw ChatFailure("没有有效的变量更新块")
                val combined = if (correction == null) updates else {
                    // 先在本轮结算后的快照上只试算增量，再从上一楼重放，避免恢复被脚本删除的字段。
                    val base = before ?: throw ChatFailure("没有可校正的变量")
                    if (evaluate(chat, branch, path, updates, strict = true, trialBase = base) == base)
                        throw ChatFailure("校正未产生变化")
                    val previous = target.page(branch)["analysis"]?.jsonPrimitive?.content ?: target.text
                    MvuSyntax.use { blocks(previous) } + updates
                }
                val after = evaluate(chat, branch, path, combined, strict = correction != null)
                if (correction != null && after == before) throw ChatFailure("校正未产生变化")
                MvuPreview(target, preset, combined, before, after)
            }
            ensureActive()
            if (!valid(chat, branch, preview) || chat.library.textModel(model.id) != model ||
                chat.library.services[model.serviceId] !== service || storage.mvuOptions(preset) != options) {
                throw ChatFailure("回复或模型设置已变更，请重新解析")
            }
            if (correction == null) save(chat, branch, preview, repair = false)
            else branch.analysisPreview = preview
        }
    }

    private fun buildParts(chat: Conversation, branch: Branch, path: List<ChatMessage>, options: MvuOptions,
                           correction: String?, model: ChatModel): List<PromptPart> {
        val input = chat.promptPlan(path, "", branch).input
        val previous = path.dropLast(1)
        val prior = branch.tavernFrames.stat(previous.lastOrNull())
        val story = TavernStory(previous, branch.id, branch.tavernFrames)
        val filtered = input.copy(books = options.books(input.books), history = input.scan.path.takeLast(options.history + 1),
            story = story, summary = null, local = null, scan = input.scan.copy(plotOnly = false, model = model))
        val context = PromptPlan(filtered, listOf(ChatComponents.worldBooks, ChatComponents.history)).compose()
        return buildList {
            add(PromptPart("system", "按世界书规则分析最后一条回复对变量的影响，不续写剧情。更新前变量：${prior ?: "{}"}"))
            if (options.instructions.isNotBlank()) add(PromptPart("system", options.instructions))
            addAll(context.parts)
            if (correction != null) add(PromptPart("user",
                "本轮更新后的变量：${branch.tavernFrames.stat(path.last())}。只输出相对于此结果的修正，不重复原有更新。修正要求：$correction"))
            if (options.format == MvuFormat.Text) add(PromptPart("user",
                "请在 <UpdateVariable> 内输出 MVU 变量更新命令或 <JSONPatch> 数组，以 </UpdateVariable> 结束。"))
        }
    }

    // 试算使用独立脚本上下文。失败、并发落选和未确认的校正都不能写回会话。
    private suspend fun evaluate(chat: Conversation, branch: Branch, path: List<ChatMessage>,
                                 blocks: List<String>, strict: Boolean, trialBase: JsonObject? = null): JsonObject? {
        val detached = TavernSession(state, chat, branch, path)
        val input = detached.prepareInput() ?: throw ChatFailure("变量引擎未启用")
        val rows = input.getValue("messages").jsonArray
        val last = buildJsonObject {
            rows.last().jsonObject.forEach { (key, value) -> put(key, value) }
            put("update", blocks.joinToString("\n"))
            put("strict", strict)
            trialBase?.let { put("trialBase", it) }
        }
        val trial = JsonObject(input + ("messages" to JsonArray(rows.dropLast(1) + last)))
        val result = state.tavern.replay(detached, trial)
        val key = rows.lastIndex.toString()
        val accepted = result["applied"]?.jsonObject?.get(key)?.jsonArray
        if (accepted.isNullOrEmpty() || strict && accepted.size != blocks.size) {
            throw ChatFailure("变量更新未通过解析或校验")
        }
        return result[key]?.jsonObject ?: trialBase ?: branch.tavernFrames.stat(path.getOrNull(path.lastIndex - 1))
    }

    fun confirm(chat: Conversation) {
        val branch = chat.active
        val preview = branch.analysisPreview ?: return
        run(chat, branch) {
            state.tavern.sync(chat, branch)
            if (!valid(chat, branch, preview)) throw ChatFailure("变量或回复已变更，请重新解析")
            val after = evaluate(chat, branch, branch.messages.toList(), preview.blocks, strict = true)
            if (after != preview.after) throw ChatFailure("校正结果已变更，请重新生成预览")
            save(chat, branch, preview, repair = true)
        }
    }

    fun undo(chat: Conversation) {
        val branch = chat.active
        val target = branch.messages.lastOrNull() ?: return
        val prior = target.page(branch)["beforeRepair"] ?: return
        run(chat, branch) {
            persist(chat, branch, target, prior, null)
        }
    }

    private fun valid(chat: Conversation, branch: Branch, preview: MvuPreview) =
        chat in state.chats && branch in chat.branches && chat.separateMvu && chat.preset.id == preview.preset &&
            branch.matchesMvuTarget(preview.target) && branch.tavernFrames.stat(preview.target) == preview.before

    private suspend fun save(chat: Conversation, branch: Branch, preview: MvuPreview, repair: Boolean) {
        if (!valid(chat, branch, preview)) throw ChatFailure("变量或回复已变更，请重新解析")
        val old = if (repair) preview.target.page(branch)["analysis"] ?: JsonNull else null
        persist(chat, branch, preview.target, JsonPrimitive(preview.blocks.joinToString("\n")), old)
    }

    private suspend fun persist(chat: Conversation, branch: Branch, target: ChatMessage,
                                value: JsonElement, undo: JsonElement?) {
        branch.variableWrites.withLock {
            if (!branch.matchesMvuTarget(target) || !chat.separateMvu) throw ChatFailure("回复已变更")
            val patch = target.page(branch).toMutableMap()
            if (value == JsonNull) patch.remove("analysis") else patch["analysis"] = value
            if (undo == null) patch.remove("beforeRepair") else patch["beforeRepair"] = undo
            val extension = MessageExtension(target.contentRevision, JsonObject(patch).toString())
            if (!chat.saveExtension(target.id, tavernPageOwner(branch.id), extension)) throw ChatFailure("变量保存失败")
        }
        branch.analysisPreview = null
        state.tavern.sync(chat, branch)
    }

    private fun run(chat: Conversation, branch: Branch, block: suspend CoroutineScope.() -> Unit) {
        if (branch.analysis != null) return
        branch.analysisError = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            chat.trackModelTask(coroutineContext.job)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                branch.analysisError = (e as? ChatFailure)?.hint ?: "变量解析失败，请检查解析规则与模型设置"
            } finally {
                if (branch.analysis === coroutineContext.job) branch.analysis = null
            }
        }
        branch.analysis = job
        job.start()
    }
}
