package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.TavernSend
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import io.github.kineks0_0.luminaweave.domain.regex.applyScripts
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*

/** 请求编号只在发起请求的 QuickJS 或 WebView 内有效。 */
internal class TavernRequests(
    private val session: TavernSession,
    private val scope: CoroutineScope,
    private val source: ChatMessage? = null,
    private val reply: suspend (JsonObject) -> Unit
) {
    private val jobs = mutableMapOf<Int, Job>()
    val running get() = jobs.isNotEmpty()
    private val chat = session.chat
    private val state = session.state

    private fun current() = session.active() && state.tavern.session === session &&
        session.frontend?.allows(TavernSend) == true && (source == null || chat.storyPath.any {
            it.id == source.id && it.contentRevision == source.contentRevision && !it.fromUser
        })

    fun accept(requests: JsonArray, interactive: Boolean) {
        for (item in requests) {
            val request = item as? JsonObject ?: continue
            val id = (request["id"] as? JsonPrimitive)?.intOrNull ?: continue
            val method = (request["method"] as? JsonPrimitive)?.content ?: continue
            if (method == "stop") {
                jobs.remove(id)?.cancel()
                continue
            }
            if (id in jobs) continue
            val job = scope.launch(start = CoroutineStart.LAZY) {
                suspend fun emit(block: JsonObjectBuilder.() -> Unit) {
                    ensureActive()
                    reply(buildJsonObject { put("id", id); block() })
                }
                try {
                    check(interactive && current() && state.tab == Tab.Chat && state.panel == null &&
                        !chat.busy && session.branch.analysis == null) { "请在当前空闲会话点击按钮请求生成" }
                    val model = checkNotNull(chat.memory.chatModel) { "请先选择聊天模型" }
                    val service = checkNotNull(chat.library.services[model.serviceId]) { "请先配置模型服务" }
                    check(!service.needsKey) { "请先填写 API 密钥" }
                    fun verify() {
                        check(current() && model.matchesExceptThinking(chat.memory.chatModel) &&
                            chat.library.services[model.serviceId] === service) { "会话或模型已变化" }
                    }
                    val params = request.getValue("params").jsonObject
                    val plan = chat.promptPlan(input = params["user_input"]?.jsonPrimitive?.content.orEmpty())
                    val requested = params["custom_api"]?.jsonObject?.let { model.forTavernRequest(service, it) } ?: model
                    val initial = withContext(Dispatchers.Default) { plan.tavernPrompts(method, params) }
                    verify()
                    // 旧适配包在发起请求时已把角色脚本的常驻注入全部写进 injects。
                    val parts = if ((session.frontend?.tavernApi ?: 1) < 4) initial
                        else state.tavern.prepareRequest(chat, session.branch, initial)
                    require(parts.isNotEmpty()) { "提示词为空" }
                    val tokens = withContext(Dispatchers.Default) { countInput(requested, parts).total }
                    require(tokens <= requested.inputLimit) { "超出模型输入预算" }
                    verify()
                    emit { put("started", true) }
                    val result = state.tavern.client.generateTavern(service, requested, parts, params) { delta, reasoning ->
                        verify()
                        emit { put("delta", delta); if (reasoning) put("reasoning", true) }
                    }
                    verify()
                    emit { put("result", result) }
                } catch (e: Exception) {
                    ensureActive()
                    val reason = when (e) {
                        is ChatFailure -> e.hint
                        is IllegalStateException, is IllegalArgumentException -> e.message
                        else -> null
                    }
                    emit { put("error", reason ?: "模型生成失败") }
                } finally {
                    jobs.remove(id, coroutineContext.job)
                }
            }
            jobs[id] = job
            job.start()
        }
    }

    fun close() {
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
    }
}

// 卡片只能使用用户选中的服务和模型，不能借用宿主密钥访问其他地址。
private fun ChatModel.forTavernRequest(service: ChatService, api: JsonObject): ChatModel {
    val extra = api.keys - setOf("apiurl", "model", "source", "key", "max_tokens")
    require(extra.isEmpty()) { "暂不支持自定义参数 ${extra.first()}" }
    fun value(name: String) = api[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    require(value("key") == null) { "请在应用中配置模型密钥" }
    require(value("source") in listOf(null, "openai") &&
        value("apiurl")?.let { serviceUrl(it) == service.url || it.trimEnd('/') == service.url } != false &&
        value("model")?.let { it == modelId } != false) { "仅支持当前选中的模型服务和模型" }
    val limit = value("max_tokens")?.takeUnless { it == "same_as_preset" } ?: return this
    val tokens = requireNotNull(limit.toIntOrNull()?.takeIf { it > 0 }) { "无效的输出长度" }
    return copy(maxOutput = minOf(tokens, maxOutput))
}

private suspend fun ChatClient.generateTavern(
    service: ChatService, model: ChatModel, parts: List<PromptPart>, params: JsonObject,
    delta: suspend (String, Boolean) -> Unit
): JsonObject = coroutineScope {
    val streaming = params["should_stream"] == JsonPrimitive(true)
    val detailed = params["should_return_reasoning"] == JsonPrimitive(true)
    val text = StringBuilder()
    val reasoning = StringBuilder()
    // 模型回调不能挂起，按到达顺序交回脚本线程。
    val tokens = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
    val consumer = launch {
        for ((chunk, thinking) in tokens) delta(chunk, thinking)
    }
    try {
        forTask("酒馆脚本").stream(service, model, parts, retries = 0, onSent = {}, onText = {
            text.append(it)
            if (streaming) tokens.trySend(it to false)
        }, effort = model.thinking.chatEffort, onReasoning = if (!detailed) null else { chunk ->
            reasoning.append(chunk)
            if (streaming) tokens.trySend(chunk to true)
        })
    } finally {
        tokens.close()
    }
    consumer.join()
    buildJsonObject {
        put("content", text.toString())
        if (reasoning.isNotEmpty()) put("reasoning", reasoning.toString())
    }
}

internal fun PromptPlan.tavernPrompts(method: String, params: JsonObject): List<PromptPart> {
    require(method == "generate" || method == "generateRaw") { "未知的生成方式" }
    val unsupported = params.keys - setOf("injects", "user_input", "should_stream", "should_return_reasoning", "generation_id",
        "max_chat_history", "ordered_prompts", "should_silence", "preset_name", "overrides", "custom_api")
    require(unsupported.isEmpty()) { "暂不支持生成参数 ${unsupported.first()}" }
    require((params["preset_name"]?.jsonPrimitive?.content ?: "in_use") == "in_use") { "仅支持当前预设" }
    val limit = params["max_chat_history"]?.jsonPrimitive?.takeUnless { it.content == "all" }?.int
    val overrides = params["overrides"]?.jsonObject.orEmpty()
    val chat = overrides["chat_history"]?.jsonObject.orEmpty()
    val restricted = input.scan.hidden || input.scripts.any {
        it.applies(Target.User, null, false) || it.applies(Target.Reply, null, false)
    }
    val replacement = chat["prompts"]?.jsonArray?.takeUnless {
        (it.isNotEmpty() && restricted).also { blocked ->
            if (blocked) PluginLog.write("酒馆脚本", "已跳过无法核对来源的历史替换", "WARN")
        }
    }
    fun field(key: String) = overrides[key]?.jsonPrimitive?.content
    val history = if (replacement != null) emptyList() else input.history + listOfNotNull(input.sent)
    val role = input.role
    val excluded = buildSet {
        if ("world_info_before" in overrides) add(BookPosition.BeforeCharacter)
        if ("world_info_after" in overrides) {
            add(BookPosition.AfterCharacter)
            add(BookPosition.Default)
        }
        if (chat["with_depth_entries"] == JsonPrimitive(false)) add(BookPosition.AtDepth)
    }
    val books = if (excluded.isEmpty()) input.books else input.books.map { book ->
        book.copy(entries = book.entries.filterNot { it.position in excluded })
    }
    val data = input.copy(books = books, history = limit?.let { history.takeLast(it) } ?: history,
        summary = input.summary.takeIf { limit == null && replacement == null }, sent = null,
        role = if (overrides.isEmpty()) role else role?.copy(
            bio = field("char_description") ?: role.bio, personality = field("char_personality") ?: role.personality,
            scenario = field("scenario") ?: role.scenario, examples = field("dialogue_examples") ?: role.examples),
        persona = field("persona_description")?.let { input.persona?.copy(bio = it) } ?: input.persona,
        turn = params["user_input"]?.jsonPrimitive?.content.orEmpty())
    fun scriptText(value: String, author: String) = when (author) {
        "assistant" -> data.scripts.applyScripts(value, Target.Reply, 0, expand = data::expand)
        "user" -> data.scripts.applyScripts(value, Target.User, 0, expand = data::expand)
        else -> value
    }
    fun text(value: String?, role: String = "system", purpose: PromptPurpose = PromptPurpose.Fixed) =
        PromptComponent { if (!value.isNullOrBlank()) add(PromptPart(role, it.expand(value), "角色卡脚本", purpose = purpose)) }
    fun row(part: JsonObject, purpose: PromptPurpose = PromptPurpose.Fixed): PromptStep {
        val author = part.getValue("role").jsonPrimitive.content
        require(author in setOf("user", "assistant", "system") && "image" !in part) { "仅支持文本消息" }
        return text(scriptText(part.getValue("content").jsonPrimitive.content, author), author, purpose)
    }
    fun compose(steps: List<PromptStep>): List<PromptPart> {
        val order = steps.flatMap { step ->
            when {
                step === ChatComponents.identity && data.persona == null && "persona_description" in overrides ->
                    listOf(text(field("persona_description")))
                step === ChatComponents.history -> buildList {
                    chat["author_note"]?.let { add(text(it.jsonPrimitive.content)) }
                    if (replacement == null) add(step)
                    else for (item in replacement) add(row(item.jsonObject, PromptPurpose.History))
                }
                step is BookGroup && step.position == BookPosition.BeforeCharacter && "world_info_before" in overrides ->
                    listOf(text(field("world_info_before")))
                step is BookGroup && step.position == BookPosition.AfterCharacter && "world_info_after" in overrides ->
                    listOf(text(field("world_info_after")))
                else -> listOf(step)
            }
        }
        val parts = PromptPlan(data, order).compose(format = "").parts
        val injections = params["injects"]?.jsonArray ?: return parts
        val output = parts.toMutableList()
        for (item in injections) {
            val row = item.jsonObject
            val depth = row.getValue("depth").jsonPrimitive.int
            val role = row.getValue("role").jsonPrimitive.content
            require(depth >= 0 && role in setOf("system", "assistant", "user")) { "无效的注入位置或角色" }
            output.add((output.size - depth).coerceAtLeast(0), PromptPart(role, scriptText(row.getValue("content").jsonPrimitive.content, role), "脚本注入"))
        }
        return output
    }
    if (method == "generate") return compose(components)

    val prompts = params.getValue("ordered_prompts").jsonArray
    val includeInput = JsonPrimitive("user_input") !in prompts
    val order = buildList<PromptStep> {
        for (part in prompts) {
            if (part is JsonObject) {
                add(row(part))
                continue
            }
            when (part.jsonPrimitive.content) {
                "world_info_before" -> add(BookGroup(ChatComponents.worldBooks, BookPosition.BeforeCharacter))
                "world_info_after" -> {
                    add(BookGroup(ChatComponents.worldBooks, BookPosition.AfterCharacter))
                    add(BookGroup(ChatComponents.worldBooks, BookPosition.Default))
                }
                "persona_description" -> add(text(field("persona_description") ?: data.persona?.bio))
                "char_description" -> add(text(data.role?.bio))
                "char_personality" -> add(text(data.role?.personality))
                "scenario" -> add(text(data.role?.scenario))
                "dialogue_examples" -> add(text(data.role?.examples))
                "chat_history" -> {
                    add(ChatComponents.history)
                    if (includeInput) add(ChatComponents.turn)
                }
                "user_input" -> add(ChatComponents.turn)
                else -> error("未知提示词占位符 $part")
            }
        }
        if (includeInput && JsonPrimitive("chat_history") !in prompts) add(ChatComponents.turn)
    }
    return compose(order)
}
