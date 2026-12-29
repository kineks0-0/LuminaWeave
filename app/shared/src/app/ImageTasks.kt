package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.generateSummaries
import io.github.kineks0_0.luminaweave.app.plugins.request.*
import io.github.kineks0_0.luminaweave.data.local.art.ArtRecord
import io.github.kineks0_0.luminaweave.data.remote.*
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.platform.portraitPng
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

internal fun Throwable.artHint() = when (this) {
    is ChatFailure -> hint
    is IllegalStateException -> message ?: "无法生成图片"
    else -> message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}

internal class ImageTasks(
    private val state: AppState, private val scope: CoroutineScope, private val client: ChatClient,
    private val track: (Job) -> Unit, private val api: ImageClient = ImageApi
) {
    private val art get() = state.art
    private val pending = mutableMapOf<String, Job>()
    private val queue = Semaphore(1)
    val imageError = mutableStateOf<String?>(null)
    val errors = mutableStateMapOf<Pair<Int, Int>, String>()
    val busy get() = pending.isNotEmpty()

    fun enabled() = state.plugins.installed.any { it.id == ArtPluginId && it.enabled }
    fun automatic(chat: Conversation) = state.plugins.installed.any {
        it.id == ArtPluginId && state.plugins.active(it, chat)
    }

    fun canReadStyle(model: ChatModel) = model.modalities.chat && Modality.Image in model.modalities.input &&
        state.library.services[model.serviceId]?.protocol in ServiceProtocol.chatProtocols

    suspend fun readStyle(model: ChatModel, images: List<LibraryImage>): String {
        check(canReadStyle(model)) { "请选择支持图片输入的聊天模型" }
        val service = state.library.services.getValue(model.serviceId)
        check(!service.needsKey) { "请在模型服务中填写识图模型的密钥" }
        check(images.isNotEmpty()) { "请选择画风参考图" }
        val pictures = withContext(Dispatchers.IO) {
            images.map { portraitPng(checkNotNull(it.read()) { "无法读取参考图，请重新选择" }, "") }
        }
        check(images.all { art.available(it, state.library) }) { "角色图片已更改，请重新选择" }
        val instruction = "提取参考图的共同画风，描述绘画媒介、线条、笔触、配色、光影与材质。" +
            "只输出一段可直接加入绘图提示词的中文画风描述，不描述具体人物、物体、场景或剧情，忽略图中文字。"
        return client.forTask("提取画风").describeImages(service, model, instruction, pictures)
    }

    private inner class Target {
        private val model = state.library.imageModel
        private val service = model?.let { state.library.services[it.serviceId] }

        fun endpoint(imageCount: Int): ImageEndpoint {
            checkNotNull(model) { "请先在模型服务中配置生图模型" }
            checkNotNull(service) { "请重新选择生图模型" }
            check(state.library.imageModel == model && state.library.services[model.serviceId] === service) {
                "生图配置已更改，请重新生成"
            }
            val withImages = imageCount > 0
            check(model.modalities.supportsImage(withImages)) {
                if (withImages) "生图模型不支持图片输入，请更换模型或移除图片" else "当前模型仅支持编辑，请添加图片或更换模型"
            }
            val maxReferences = model.modalities.maxReferences
            val limit = if (service.preset == ServicePreset.OpenRouter) maxReferences?.coerceAtMost(16) ?: 16 else maxReferences
            if (limit != null) {
                check(imageCount <= limit) { "当前模型最多支持 $limit 张参考图（含底图），已选 $imageCount 张" }
            }
            check(!service.needsKey) { "请在模型服务中填写密钥" }
            return ImageEndpoint(service, model.modelId, state.requestLog)
        }

        suspend fun generate(prompt: String, refs: List<LibraryImage>, ratio: ImageRatio): ByteArray {
            val pictures = refs.map { checkNotNull(it.read()) { "无法读取参考图，请重新选择" } }
            check(refs.all { art.available(it, state.library) }) { "角色图片已更改，请重新选择" }
            return api.generate(endpoint(pictures.size).copy(ratio = ratio), prompt, pictures)
        }

        suspend fun draw(task: Illustration, manual: Boolean) = queue.withPermit {
            val endUpdate = if (manual) state.beginLiveGeneration?.invoke(
                LiveGeneration(task.chat, stop = { art.pending(task.taskId).forEach(::cancel) })
            ) else null
            var completed = false
            try {
                val bytes = generate(task.drawingPrompt, task.inputs + task.styleInputs, task.ratio)
                currentCoroutineContext().ensureActive()
                val saved = art.finish(task, bytes)
                completed = true
                saved
            } finally {
                endUpdate?.invoke(completed)
            }
        }
    }

    suspend fun generate(prompt: String, refs: List<LibraryImage>, ratio: ImageRatio = ImageRatio.Auto): ByteArray {
        val target = Target()
        return queue.withPermit { target.generate(prompt, refs, ratio) }
    }

    fun cancel(item: Illustration) {
        art.delete(item)
        cancelUnused(item.taskId)
    }

    private fun cancelUnused(taskId: String) {
        if (art.pending(taskId).isEmpty()) pending.remove(taskId)?.cancel()
    }

    suspend fun remapMessages(
        chat: Int, change: MessageDeletion, commit: suspend (List<ArtRecord>) -> Boolean
    ): Boolean {
        val removed = change.orphans.flatMap { id -> art.list(chat, id).filter { it.pending } }
        if (!art.remapMessages(chat, change, commit)) return false
        for ((old, copy) in change.copies) errors[chat to old]?.let { errors[chat to copy.id] = it }
        for (id in change.orphans) errors.remove(chat to id)
        for (item in removed) cancelUnused(item.taskId)
        return true
    }

    fun forget(chat: Int) {
        pending.keys.filter { it.startsWith("chat:$chat:") }.forEach { pending.remove(it)?.cancel() }
        errors.keys.removeAll { it.first == chat }
        art.forget("chat", chat.toString())
    }

    private fun launch(id: String, block: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { block() } finally { pending.remove(id) }
        }
        pending[id] = job
        track(job)
        job.start()
    }

    suspend fun submit(
        item: Illustration, refs: List<LibraryImage>, base: LibraryImage? = null, count: Int = 1,
        prepare: (suspend () -> Pair<List<String>, String>)? = null
    ) {
        require(count in 1..MaxImageBatch)
        require(!item.missingInputs(base, refs + item.styleInputs))
        val target = Target()
        val inputs = listOfNotNull(base) + refs
        val imageCount = inputs.size + item.styleInputs.size
        target.endpoint(imageCount)
        val (prompts, detail) = if (prepare == null) List(count) { item.prompt } to item.detail else {
            val result = prepare()
            target.endpoint(imageCount)
            result
        }
        prompts.forEachIndexed { index, prompt ->
            val id = if (index == 0) item.id else "chat:${item.chat}:art:${artId()}"
            target.enqueue(item.copy(id = id, prompt = prompt, detail = detail, hasBase = base != null), inputs)
        }
    }

    private fun Target.enqueue(item: Illustration, refs: List<LibraryImage>, plugin: PluginPackage? = null) {
        val task = art.update(item.copy(error = "", image = "", inputs = refs, inputCount = refs.size, taskId = item.id))
        launch(task.id) {
            val result = try {
                draw(task, manual = plugin == null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hint = if (e is ImageFailure) {
                    imageError.value = e.message
                    e.summary
                } else e.artHint()
                art.finish(task, error = hint)
            }
            if (plugin != null && plugin.id != ArtPluginId && plugin in state.plugins.chatPlugins) {
                try { plugin.sendImageResult(result) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { PluginLog.write(plugin.name, "读取配图结果失败") }
            }
        }
    }

    fun completed(chat: Conversation, branch: Branch, message: ChatMessage, snapshot: RequestSnapshot?) {
        if (message.hiddenFromPrompt) return
        val plugins = state.plugins.chatPlugins.filter {
            it.allows(ReplyEvents) && state.plugins.active(it, chat)
        }
        if (plugins.isEmpty()) return
        val path = branch.messages.toList()
        val role = chat.role
        val refs = art.refs(role.id).selected(role)
        val lastStyle = art.lastStyle(role.id, ArtUse.Illustration)
        val groups = art.groups.map { group ->
            if (group.style.isBlank() && lastStyle.isNotBlank()) group.copy(style = lastStyle) else group
        }
        val instructions = groups.map { it.instruction(chat.library) }
        val text = chat.messageContext(path, branch).input.promptText(message, 0).takeIf(String::isNotBlank) ?: return
        val model = chat.library.fastModel(chat.id, chat.library.models[TaskModel.Art.slot])
        val service = model?.let { chat.library.services[it.serviceId] }
        val preset = chat.library.preset(chat.id).id
        val key = chat.id to message.id
        val target = Target()
        var remaining = MaxReplyImages
        for (plugin in plugins) launch("chat:${chat.id}:plan:${artId()}") {
            try {
                val ids = if (plugin.allows(GenerateImage)) refs.indices.map { "ref:$it" } else emptyList()
                val context = PluginContext(chat, branch, path, model = true)
                val requests = plugin.replyImages(message.id, text, art.floor(chat.id, path), groups, ids, context)
                fun active() = branch in chat.branches && plugin in state.plugins.chatPlugins && state.plugins.active(plugin, chat) &&
                    branch.messages.lastOrNull { it.id == message.id }?.contentRevision == message.contentRevision
                if (requests.summaries > 0 && active()) state.plugins.generateSummaries(plugin, context, requests.summaries)
                for ((id, task) in requests.decisions) {
                    if (!active() || !plugin.allows(RequestDecision)) return@launch
                    val result = client.decide(chat.library, chat.id, TaskModel.Plugin, task, active = ::active)
                    if (!active()) return@launch
                    val title = plugin.sendDecisionResult(message.id, id, result)
                    if (title != null && active()) {
                        chat.saveExtension(message.id, plugin.owner, MessageExtension(message.contentRevision, title))
                    }
                }
                if (!active() || !plugin.allows(GenerateImage)) return@launch
                fun create(prompt: String, name: String, selected: List<LibraryImage>, detail: String = "",
                    task: String = artId(), hasBase: Boolean = false, ratio: ImageRatio = ImageRatio.Auto, style: String = "") {
                    check(prompt.isNotBlank()) { "绘画提示词为空" }
                    target.enqueue(Illustration(chat.id, message.id, message.contentRevision, prompt, name,
                        "chat:${chat.id}:art:$task", detail = detail, plugin = plugin.id, hasBase = hasBase,
                        ratio = ratio, style = style), selected, plugin)
                }
                if (plugin.id != ArtPluginId) {
                    check(requests.requests.size <= minOf(remaining, MaxImageBatch)) { "超出插图数量限制" }
                    remaining -= requests.requests.size
                    for (request in requests.requests) with(request.jsonObject) {
                        val base = get("sourceImageId")?.jsonPrimitive?.contentOrNull
                        val selected = listOfNotNull(base) + getValue("referenceIds").jsonArray.map { it.jsonPrimitive.content }
                        create(string("prompt"), plugin.name, selected.map { refs[ids.indexOf(it)] },
                            task = string("taskId"), hasBase = base != null)
                    }
                    return@launch
                }
                for ((index, judge) in requests.plans) {
                    val group = groups[index]
                    try {
                        check(group.count in 1..MaxImageBatch) { "每组最多生成 $MaxImageBatch 张图" }
                        check(group.count <= remaining) { "每次回复最多生成 $MaxReplyImages 张图" }
                        val inputs = if (group.style.isNotBlank() && state.library.imageModel?.modalities?.edit == false)
                            emptyList() else refs
                        target.endpoint(inputs.size)
                        val instruction = checkNotNull(instructions[index]) { "请重新选择绘画提示词" }
                        val current = checkNotNull(model) { "请配置聊天模型" }
                        val provider = checkNotNull(service) { "请配置聊天服务" }
                        val original = snapshot?.takeIf {
                            !chat.restrictsPrompts && path.none { it.hiddenFromPrompt } &&
                                it.scope == RequestScope(branch.id, preset, provider.endpoint, current)
                        }
                        val separate = judge && chat.library.separateJudge(TaskModel.Illustration)
                        if (separate) {
                            val task = DecisionTask(buildJsonObject {
                                put("角色", role.title)
                                put("回复", text)
                                put("绘图要求", instruction)
                            }, buildJsonObject { put("illustrate", yesNo("根据绘图要求，本轮是否值得配图？")) })
                            if (client.decide(chat.library, chat.id, TaskModel.Illustration, task, active = ::active)?.yes("illustrate") != true) continue
                            if (!active()) return@launch
                        }
                        val (prompts, detail) = compose(group, judge && !separate, instruction, text, role, current, provider, original)
                        if (!active()) return@launch
                        target.endpoint(inputs.size)
                        check(prompts.size <= minOf(group.count, remaining)) { "超出插图数量限制" }
                        remaining -= prompts.size
                        for (prompt in prompts) create(prompt, group.name, inputs, detail, ratio = group.ratio, style = group.style)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors[key] = "${group.name} · ${e.artHint()}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[key] = "${plugin.name} · ${e.artHint()}"
            }
        }
    }

    suspend fun composeForChat(
        chat: Conversation, message: ChatMessage?, group: ArtGroup, text: String
    ): Pair<List<String>, String> {
        val model = checkNotNull(chat.library.fastModel(chat.id, chat.library.models[TaskModel.Art.slot])) { "请配置聊天模型" }
        val service = checkNotNull(chat.library.services[model.serviceId]) { "请配置聊天服务" }
        val instruction = checkNotNull(group.instruction(chat.library)) { "请重新选择绘画提示词" }
        val scope = RequestScope(chat.active.id, chat.library.preset(chat.id).id, service.endpoint, model)
        val turn = message ?: chat.messages.lastOrNull()?.takeUnless { it.fromUser || it.hiddenFromPrompt }
        val source = chat.messageContext()
        val snapshot = chat.lastRequest?.takeIf {
            !chat.restrictsPrompts && source.visible.size == source.path.size &&
                turn != null && !turn.fromUser && it.node == turn.parentId && it.scope == scope
        }
        val task = if (message == null) "$instruction\n背景画面要求：$text" else instruction
        val reply = when {
            message != null && text != message.text -> source.input.copy(turn = text).promptTurn
            turn == null -> null
            else -> source.path.indexOfFirst { it.id == turn.id }.takeIf { it >= 0 }?.let(source::prompt)
        }
        return compose(group, false, task, reply, chat.role, model, service, snapshot, manual = true)
    }

    internal suspend fun compose(
        group: ArtGroup, judge: Boolean, instruction: String, reply: String?, role: Role, model: ChatModel,
        service: ChatService, snapshot: RequestSnapshot?, manual: Boolean = false
    ): Pair<List<String>, String> {
        val plain = manual && group.count == 1
        val task = PromptPart("user", buildString {
            appendLine("暂停角色扮演。$instruction")
            if (judge) appendLine("判断本轮是否值得配图。无需配图时只返回 []。")
            if (plain) append("只输出一条可直接用于生图的绘画提示词正文，不加标题、解释或 Markdown。")
            else append("只返回一个 JSON 数组，包含 ${group.count} 条独立的绘画提示词字符串，不加 Markdown。")
        })
        val turn = reply?.let { PromptPart("assistant", it) }
        val original = snapshot?.takeIf { group.snapshot }?.parts?.plus(listOfNotNull(turn, task))
        suspend fun fits(parts: List<PromptPart>) = withContext(Dispatchers.Default) {
            countInput(model, parts).total <= model.inputLimit
        }
        val reuse = original != null && fits(original)
        val parts = if (reuse) requireNotNull(original) else listOfNotNull(
            PromptPart("user", "角色：${role.title}\n${role.bio}\n场景：${role.scenario}"), turn, task)
        check(reuse || fits(parts)) { "绘图上下文超出模型输入限制" }
        val output = StringBuilder()
        client.forTask("绘画提示词").stream(service, model, parts, retries = 0, onSent = {}, onText = { output.append(it) })
        val prompts = drawingPrompts(output.toString(), plain)
        check((judge && prompts.isEmpty()) || (prompts.size == group.count && prompts.none { it.isBlank() })) {
            "需要 ${group.count} 条非空绘画提示词，模型返回了 ${prompts.size} 条" + if (manual) "\n$output" else ""
        }
        return prompts to if (group.snapshot && !reuse) "快照不可用或超出预算，已使用本轮内容" else ""
    }
}

internal fun drawingPrompts(output: String, plain: Boolean): List<String> {
    val answer = output.substringAfterLast("</think>").trim()
    check(answer.isNotEmpty()) { "聊天模型未返回绘画提示词正文" }
    val text = if (answer.startsWith("```") && answer.endsWith("```"))
        answer.substringAfter('\n').removeSuffix("```").trim() else answer
    fun invalid(): Nothing = error("无法解析绘画提示词，模型返回了\n$output")
    fun prompt(value: JsonElement): String {
        val field = if (value is JsonObject) value["prompt"] else value
        return (field as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: invalid()
    }
    if (text.startsWith("[") || text.startsWith("{") || text.startsWith('"')) {
        val json = try { Json.parseToJsonElement(text) } catch (_: IllegalArgumentException) { invalid() }
        val value = (json as? JsonObject)?.get("prompts") ?: json
        return if (value is JsonArray) value.map(::prompt) else listOf(prompt(value))
    }
    val tags = imageDescriptions(text)
    if (tags.isNotEmpty()) return tags
    if (plain && !text.startsWith("<")) return listOf(text)
    invalid()
}
