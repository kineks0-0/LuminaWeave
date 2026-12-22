package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.mutableStateMapOf
import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.data.remote.*
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

internal fun Throwable.artHint() = when (this) {
    is ChatFailure -> hint
    is IllegalStateException -> message ?: "无法生成图片"
    else -> "无法完成请求，请检查网络、模型和图片格式"
}

internal class ImageTasks(
    private val state: AppState, private val scope: CoroutineScope, private val client: ChatClient,
    private val track: (Job) -> Unit, private val api: ImageClient = ImageApi
) {
    private val art get() = state.art
    private val pending = mutableMapOf<String, Job>()
    private val queue = Semaphore(1)
    val errors = mutableStateMapOf<Pair<Int, Int>, String>()
    val busy get() = pending.isNotEmpty()

    fun enabled() = state.plugins.installed.any { it.id == ArtPluginId && it.enabled }
    fun automatic(chat: Conversation) = state.plugins.installed.any {
        it.id == ArtPluginId && state.plugins.active(it, chat)
    }

    private inner class Target {
        private val model = state.library.imageModel
        private val service = model?.let { state.library.services[it.serviceId] }

        fun endpoint(withImages: Boolean): ImageEndpoint {
            checkNotNull(model) { "请先在模型服务中配置生图模型" }
            checkNotNull(service) { "请重新选择生图模型" }
            check(state.library.imageModel == model && state.library.services[model.serviceId] === service) {
                "生图配置已更改，请重新生成"
            }
            check(model.modalities.supportsImage(withImages)) {
                if (withImages) "生图模型不支持图片输入，请更换模型或移除图片" else "当前模型仅支持编辑，请添加图片或更换模型"
            }
            check(!service.needsKey) { "请在模型服务中填写密钥" }
            return ImageEndpoint(service, model.modelId)
        }

        suspend fun generate(prompt: String, refs: List<LibraryImage>) = queue.withPermit {
            val pictures = refs.map { checkNotNull(it.read()) { "无法读取参考图，请重新选择" } }
            check(refs.all { art.available(it, state.library) }) { "角色图片已更改，请重新选择" }
            api.generate(endpoint(pictures.isNotEmpty()), prompt, pictures)
        }
    }

    suspend fun generate(prompt: String, refs: List<LibraryImage>) = Target().generate(prompt, refs)

    fun cancel(item: Illustration) {
        pending.remove(item.id)?.cancel()
        art.delete(item)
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

    fun submit(item: Illustration, refs: List<LibraryImage>, base: LibraryImage? = null, count: Int = 1) {
        require(count in 1..MaxImageBatch)
        require(!item.missingInputs(base, refs))
        val target = Target()
        val inputs = listOfNotNull(base) + refs
        repeat(count) { index ->
            val id = if (index == 0) item.id else "chat:${item.chat}:art:${artId()}"
            target.enqueue(item.copy(id = id, hasBase = base != null), inputs)
        }
    }

    private fun Target.enqueue(item: Illustration, refs: List<LibraryImage>, plugin: PluginPackage? = null) {
        val task = art.update(item.copy(error = "", image = "", inputs = refs, inputCount = refs.size))
        launch(task.id) {
            val result = try {
                val bytes = this@enqueue.generate(task.prompt, refs)
                currentCoroutineContext().ensureActive()
                art.update(task.copy(inputs = emptyList(), inputCount = 0, hasBase = false), bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                art.update(task.copy(error = e.artHint()))
            }
            if (plugin != null && plugin.id != ArtPluginId && plugin in state.plugins.chatPlugins) {
                try { plugin.sendImageResult(result) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { PluginLog.write(plugin.name, "读取配图结果失败") }
            }
        }
    }

    fun completed(chat: Conversation, branch: Branch, message: ChatMessage, snapshot: RequestSnapshot?) {
        val plugins = state.plugins.chatPlugins.filter {
            it.allows(ReplyEvents) && state.plugins.active(it, chat)
        }
        if (plugins.isEmpty()) return
        val path = branch.messages.toList()
        val role = chat.role
        val refs = art.refs(role.id).selected(role)
        val groups = art.groups
        val instructions = groups.map { it.instruction(chat.library) }
        val text = message.text
        val model = chat.memory.chatModel
        val service = model?.let { chat.library.services[it.serviceId] }
        val preset = chat.library.preset(chat.id).id
        val key = chat.id to message.id
        val target = Target()
        var remaining = MaxReplyImages
        for (plugin in plugins) launch("chat:${chat.id}:plan:${artId()}") {
            try {
                val ids = if (plugin.allows(GenerateImage)) refs.indices.map { "ref:$it" } else emptyList()
                val requests = plugin.replyImages(message.id, text, art.floor(chat.id, path), groups, ids)
                fun active() = plugin in state.plugins.chatPlugins && state.plugins.active(plugin, chat) &&
                    branch.messages.lastOrNull { it.id == message.id }?.contentRevision == message.contentRevision
                if (!active() || !plugin.allows(GenerateImage)) return@launch
                fun create(prompt: String, name: String, selected: List<LibraryImage>, detail: String = "",
                    task: String = artId(), hasBase: Boolean = false) {
                    check(prompt.isNotBlank()) { "绘画提示词为空" }
                    target.enqueue(Illustration(chat.id, message.id, message.contentRevision, prompt, name,
                        "chat:${chat.id}:art:$task", detail = detail, plugin = plugin.id, hasBase = hasBase), selected, plugin)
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
                for (plan in requests.plans) {
                    val spec = plan.jsonObject
                    val index = spec.getValue("index").jsonPrimitive.int
                    val group = groups[index]
                    try {
                        check(group.count in 1..MaxImageBatch) { "每组最多生成 $MaxImageBatch 张图" }
                        check(group.count <= remaining) { "每次回复最多生成 $MaxReplyImages 张图" }
                        target.endpoint(refs.isNotEmpty())
                        val instruction = checkNotNull(instructions[index]) { "请重新选择绘画提示词" }
                        val direct = spec.getValue("prompts").jsonArray.map { it.jsonPrimitive.content }
                        val (prompts, detail) = if (direct.isNotEmpty()) direct to "" else {
                            val current = checkNotNull(model) { "请配置聊天模型" }
                            val provider = checkNotNull(service) { "请配置聊天服务" }
                            val original = snapshot?.takeIf { it.scope == RequestScope(branch.id, preset, provider.endpoint, current.modelId) }
                            compose(group, spec.flag("judge"), instruction, text, role, current, provider, original)
                        }
                        if (!active()) return@launch
                        target.endpoint(refs.isNotEmpty())
                        check(prompts.size <= minOf(group.count, remaining)) { "超出插图数量限制" }
                        remaining -= prompts.size
                        for (prompt in prompts) create(prompt, group.name, refs, detail)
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

    internal suspend fun compose(
        group: ArtGroup, judge: Boolean, instruction: String, reply: String, role: Role, model: ChatModel,
        service: ChatService, snapshot: RequestSnapshot?
    ): Pair<List<String>, String> {
        val task = PromptPart("user", buildString {
            appendLine("暂停角色扮演。$instruction")
            if (judge) appendLine("判断本轮是否值得配图。无需配图时只返回 []。")
            append("只返回一个 JSON 数组，包含 ${group.count} 条独立的绘画提示词字符串，不加 Markdown。")
        })
        val turn = PromptPart("assistant", reply)
        val original = snapshot?.takeIf { group.snapshot }?.parts?.plus(turn)?.plus(task)
        suspend fun fits(parts: List<PromptPart>) = withContext(Dispatchers.Default) {
            countInput(model, parts).total <= model.inputLimit
        }
        val reuse = original != null && fits(original)
        val parts = if (reuse) requireNotNull(original) else listOf(
            PromptPart("user", "角色：${role.title}\n${role.bio}\n场景：${role.scenario}"), turn, task)
        check(reuse || fits(parts)) { "绘图上下文超出模型输入限制" }
        val output = StringBuilder()
        client.stream(service, model, parts, retries = 0, onSent = {}, onText = { output.append(it) })
        val json = output.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val prompts = try {
            Json.parseToJsonElement(json).jsonArray.map { it.jsonPrimitive.also { value -> require(value.isString) }.content.trim() }
        } catch (_: IllegalArgumentException) { error("模型未返回有效的绘画提示词") }
        check((judge && prompts.isEmpty()) || (prompts.size == group.count && prompts.none { it.isBlank() })) {
            "模型返回的绘画提示词数量不符"
        }
        return prompts to if (group.snapshot && !reuse) "快照不可用或超出预算，已使用本轮内容" else ""
    }
}
