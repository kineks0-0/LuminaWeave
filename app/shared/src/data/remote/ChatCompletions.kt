package io.github.kineks0_0.luminaweave.data.remote

import ai.koog.http.client.KoogHttpClient
import ai.koog.http.client.KoogHttpClientException
import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAIResponsesParams
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.base.models.ReasoningEffort
import ai.koog.prompt.executor.clients.openai.models.ReasoningConfig
import ai.koog.prompt.executor.clients.openai.models.ReasoningSummary
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.streaming.IncompleteStreamException
import ai.koog.prompt.streaming.StreamFrame
import io.github.kineks0_0.luminaweave.domain.llm.AgentRequest
import io.github.kineks0_0.luminaweave.domain.llm.AgentCall
import io.github.kineks0_0.luminaweave.domain.llm.ToolsUnsupported
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.domain.llm.TaskChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.EffortSupport
import io.github.kineks0_0.luminaweave.domain.llm.ListedModel
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.MvuFormat
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.putGeneration
import io.github.kineks0_0.luminaweave.domain.llm.withoutImagePath
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.domain.llm.DecisionProvider
import io.github.kineks0_0.luminaweave.domain.llm.DecisionTask
import io.ktor.client.request.*
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.io.IOException
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.EventListener
import kotlin.io.encoding.Base64
import kotlin.reflect.KClass

private const val outputLimit = "输出已达上限，请调高模型的最大输出后重试"
private const val filteredOutput = "模型服务拦截了本次输出"

private class StreamingClient(
    private val client: KoogHttpClient, private val responses: Boolean, private val diagnostics: ReplyDiagnostics?,
    private val key: String
) : KoogHttpClient by client {
    override fun <T : Any, R : Any, O : Any> sse(
        path: String, requestBody: T, requestBodyType: KClass<T>, dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R, processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>, headers: Map<String, String>
    ): Flow<O> = client.sse(path, requestBody, requestBodyType, dataFilter,
        { data ->
            diagnostics?.record(data)
            if ("\"error\"" in data || "\"response.incomplete\"" in data) checkEvent(data)
            decodeStreamingResponse(if (responses) withoutEcho(data) else normalizeReasoning(data))
        }, processStreamingChunk, parameters, headers)

    // HTTP 200 的流也可能以错误事件结束，先读取错误再交给协议解码器。
    private fun checkEvent(data: String) {
        val event = Json.parseToJsonElement(data).jsonObject
        val response = event["response"] as? JsonObject
        if (event.text("type") == "response.incomplete") {
            when ((response?.get("incomplete_details") as? JsonObject)?.text("reason")) {
                "max_output_tokens" -> throw ChatFailure(outputLimit)
                "content_filter" -> throw ChatFailure(filteredOutput)
            }
        }
        val error = when (event.text("type")) {
            "error" -> event["error"] ?: event
            "response.failed" -> response?.get("error") ?: event
            else -> event["error"]?.takeUnless { it is JsonNull } ?: return
        }
        val message = (error as? JsonObject)?.text("message") ?: (error as? JsonPrimitive)?.contentOrNull
        if (message.isNullOrBlank()) throw ChatFailure("模型服务返回错误")
        val detail = if (key.isEmpty()) message else message.replace(key, "[已隐藏]")
        throw ChatFailure("模型服务返回错误：${detail.take(300)}")
    }

    // 中转服务可能同时返回多种思考字段，优先保留 Koog 原生读取的 reasoning_content。
    private fun normalizeReasoning(data: String): String {
        if ("\"reasoning\"" !in data && "\"reasoning_details\"" !in data) return data
        val event = Json.parseToJsonElement(data).jsonObject
        val choices = event["choices"] as? JsonArray ?: return data
        val normalized = choices.map { choice ->
            val delta = choice.jsonObject["delta"] as? JsonObject ?: return@map choice
            if (delta.text("reasoning_content") != null) return@map choice
            val text = delta.text("reasoning") ?: (delta["reasoning_details"] as? JsonArray)
                ?.mapNotNull { detail ->
                    val item = detail as? JsonObject ?: return@mapNotNull null
                    item.text("text") ?: item.text("summary")
                }?.joinToString("")?.takeIf { it.isNotEmpty() } ?: return@map choice
            val updated = JsonObject(delta + ("reasoning_content" to JsonPrimitive(text)))
            JsonObject(choice.jsonObject + ("delta" to updated))
        }
        return JsonObject(event + ("choices" to JsonArray(normalized))).toString()
    }

    private fun JsonObject.text(key: String) =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content

    // Koog 1.4 的枚举读不了 xhigh、max 等回显值，只去掉 Responses 回显的请求配置。
    private fun withoutEcho(data: String): String {
        if ("\"response\"" !in data || "\"reasoning\"" !in data) return data
        val event = Json.parseToJsonElement(data).jsonObject
        val response = event["response"] as? JsonObject ?: return data
        return JsonObject(event + ("response" to JsonObject(response - "reasoning"))).toString()
    }
}

private fun Exception.toChatFailure(preset: ServicePreset?): ChatFailure {
    if (this is ChatFailure) return this
    val causes = generateSequence<Throwable>(this) { it.cause }.toList()
    causes.filterIsInstance<ChatFailure>().firstOrNull()?.let { return it }
    // Responses 的输出截断和流提前关闭都会缺少完成事件。
    if (causes.any { it is IncompleteStreamException }) {
        return ChatFailure("回复不完整，请检查模型的最大输出或网络连接后重试")
    }
    val http = causes.filterIsInstance<KoogHttpClientException>().firstOrNull()
    val body = http?.errorBody.orEmpty().lowercase()
    // 只重试 OpenRouter 转发前的余额核实超时，其他 429 仍交给用户处理。
    if (preset == ServicePreset.OpenRouter && http?.statusCode == 429) {
        val source = runCatching {
            Json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
                ?.get("metadata")?.jsonObject?.get("limit_source")?.jsonPrimitive?.content
        }.getOrNull()
        if (source == "openrouter_admission_control") {
            val retry = causes.filterIsInstance<SSEClientException>().firstOrNull()
                ?.response?.headers?.get(HttpHeaders.RetryAfter)?.toLongOrNull()
            return ChatFailure("OpenRouter 余额核实超时，请稍后重试", transient = true,
                retryAfterSeconds = (retry ?: 5L).coerceIn(1, 60))
        }
    }
    val limitErrors = listOf(
        "context_length_exceeded", "maximum context length", "context window", "prompt is too long", "input_too_long"
    )
    if (http?.statusCode == 413 || limitErrors.any { it in body }) {
        return ChatFailure("服务提示输入超限，请缩短内容或调整模型容量", overLimit = true)
    }
    if (preset == ServicePreset.DeepSeek && http?.statusCode == 402) return ChatFailure("服务账户余额不足")
    return when (val code = http?.statusCode) {
        401, 403 -> ChatFailure("鉴权失败，请检查 API 密钥")
        404 -> ChatFailure("请检查服务地址和模型 ID")
        429 -> ChatFailure("请求过于频繁，请稍后重试")
        408, in 500..599 -> ChatFailure("服务暂时不可用", transient = true)
        else -> when {
            code != null && code >= 400 -> ChatFailure("请求被拒绝，请检查模型配置")
            causes.any { it is IOException } -> ChatFailure("网络连接失败", transient = true)
            else -> ChatFailure("无法读取服务响应，请检查接口协议")
        }
    }
}

internal object ChatCompletions : ChatClient by OpenAIChatClient()

internal suspend fun <T> modelRequest(
    log: RequestLog?, service: ChatService, model: String, purpose: String, effort: Effort? = null,
    report: ((RequestTrace) -> Unit)? = null, protocol: ServiceProtocol = service.protocol,
    block: suspend (ReplyDiagnostics?) -> T
): T {
    val entry = log?.start(purpose, service.name, model)
    if (entry == null && report == null) return block(null)
    val diagnostics = ReplyDiagnostics(protocol, model, effort)
    var error: String? = null
    try {
        return block(diagnostics)
    } catch (e: Exception) {
        error = when {
            e is CancellationException || !currentCoroutineContext().isActive -> "已停止"
            e is ImageFailure -> e.summary
            else -> e.toChatFailure(service.preset).hint
        }
        throw e
    } finally {
        val duration = diagnostics.elapsed
        // 停止流式生成时也要写完已经收到的内容，并结束列表中的进行中状态。
        withContext(NonCancellable) {
            val trace = withContext(Dispatchers.IO) { diagnostics.result(service.key, error) }
            val stored = if (entry == null) trace else log.finish(entry, trace, error, duration,
                diagnostics.inputImages, diagnostics.outputImage)
            report?.invoke(stored)
        }
    }
}

internal class OpenAIChatClient(
    private val log: () -> RequestLog? = { null }, private val purpose: String = "聊天",
    private val report: ((RequestTrace) -> Unit)? = null
) : TaskChatClient {
    override fun withDiagnostics(report: (RequestTrace) -> Unit) = OpenAIChatClient(log, purpose, report)
    override fun withTask(purpose: String) = OpenAIChatClient(log, purpose, report)

    private fun transport(onSent: () -> Unit = {}, diagnostics: ReplyDiagnostics? = null) = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                retryOnConnectionFailure(false)
                if (diagnostics != null) addInterceptor(diagnostics)
                eventListener(object : EventListener() {
                    // 请求体写完后才记入“上次请求”，连接失败时保留之前的快照。
                    override fun requestBodyEnd(call: Call, byteCount: Long) = onSent()
                })
            }
        }
    }

    private fun HttpClient.koogClient(service: ChatService): KtorKoogHttpClient {
        val headers = if (service.key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${service.key}")
        val base = if (service.protocol == ServiceProtocol.Images) service.url.trimEnd('/').withoutImagePath() else service.url
        return KtorKoogHttpClient.Factory(this).create(
            clientName = "LuminaWeave", baseUrl = base, headers = headers,
            connectTimeoutMillis = 15_000, socketTimeoutMillis = 120_000,
            json = Json { ignoreUnknownKeys = true }
        )
    }

    override suspend fun decisions(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject {
        val protocol = if (service.protocol.decisionOnly) service.protocol else ServiceProtocol.Decisions
        val google = protocol == ServiceProtocol.GeminiDecision
        val body = buildJsonObject {
            put("model", model.modelId)
            if (google) put("input", task.state.toString()) else put("state", task.state)
            put("questions", task.questions)
        }.toString()
        return modelRequest(log(), service, model.modelId, purpose, report = report, protocol = protocol) { diagnostics ->
            transport(diagnostics = diagnostics).use { client ->
                val response = client.post("${service.url}/${protocol.path}") {
                    contentType(ContentType.Application.Json)
                    if (google) header("x-goog-api-key", service.key)
                    else if (service.key.isNotBlank()) bearerAuth(service.key)
                    setBody(body)
                }
                val raw = response.bodyAsText()
                if (!response.status.isSuccess()) throw ChatFailure("判断请求失败 (${response.status.value})")
                Json.parseToJsonElement(raw).jsonObject.getValue("answers").jsonObject
            }
        }
    }

    override suspend fun models(service: ChatService): List<ListedModel> = withContext(Dispatchers.IO) {
        val provider = DecisionProvider.entries.find { it.url == service.url && it.protocol == service.protocol }
        if (provider != null) return@withContext provider.ids.map {
            ListedModel(it, output = setOf(Modality.Decisions))
        }
        try {
            val router = service.includesImageCatalog && service.preset == ServicePreset.OpenRouter
            val siliconFlowChat = service.preset?.isSiliconFlow == true && service.protocol in ServiceProtocol.chatProtocols
            suspend fun <T> fetch(path: String, parse: (String) -> T) = modelRequest(log(), service, "", "获取模型",
                protocol = if (path == "images/models") ServiceProtocol.Images else service.protocol) { diagnostics ->
                val body = transport(diagnostics = diagnostics).use { client ->
                    if (router || siliconFlowChat) {
                        val response = client.get("${service.url}/$path") {
                            if (siliconFlowChat) parameter("sub_type", "chat")
                            else if (path == "models") parameter("output_modalities", "text,decisions")
                            bearerAuth(service.key)
                        }
                        val raw = response.bodyAsText()
                        if (!response.status.isSuccess()) throw ChatFailure("获取模型失败 (${response.status.value})")
                        raw
                    } else {
                        client.koogClient(service).use { it.get(path, String::class) }
                    }
                }
                parse(body)
            }
            var failure: Exception? = null
            suspend fun <T> catalog(path: String, empty: T, parse: (String) -> T): T = try {
                fetch(path, parse)
            } catch (e: Exception) {
                if (!service.includesImageCatalog || e is CancellationException) throw e
                ensureActive()
                if (failure == null) failure = e
                empty
            }
            suspend fun rows(path: String) = catalog(path, JsonArray(emptyList())) {
                Json.parseToJsonElement(it).jsonObject.getValue("data").jsonArray
            }
            val (data, imageList) = if (service.protocol == ServiceProtocol.Images) {
                try {
                    rows("images/models") to true
                } catch (e: KoogHttpClientException) {
                    if (e.statusCode != 404 && e.statusCode != 405) throw e
                    rows("models") to false
                }
            } else rows("models") to false
            val images = if (router) catalog("images/models", emptyMap(), ::openRouterImages) else emptyMap()
            fun parse(data: JsonArray, imageList: Boolean) = data.mapNotNull {
                val row = it.jsonObject
                if (service.preset == ServicePreset.OpenUncensored && row["available"] == JsonPrimitive(false)) return@mapNotNull null
                val id = row["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                fun modalities(direction: String) = row["${direction}_modalities"].modelModalities()
                    ?: (row["architecture"] as? JsonObject)?.get("${direction}_modalities").modelModalities()
                    ?: (row["modalities"] as? JsonObject)?.get(direction).modelModalities()
                if (imageList) {
                    val operations = row["operations"] as? JsonArray
                    val input = if (operations == null) modalities("input") else buildSet {
                        if (JsonPrimitive("generate") in operations) add(Modality.Text)
                        if (JsonPrimitive("edit") in operations) add(Modality.Image)
                    }.ifEmpty { return@mapNotNull null }
                    return@mapNotNull ListedModel(id, input = input, output = modalities("output") ?: setOf(Modality.Image),
                        maxReferences = (row["max_input_images"] as? JsonPrimitive)?.intOrNull)
                }
                val provider = row["top_provider"] as? JsonObject
                fun limit(value: JsonElement?) = (value as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                val capacity = limit(provider?.get("context_length")) ?: limit(row["context_window"]) ?: limit(row["context_length"])
                val preset = service.preset?.models?.find { it.id == id }?.effort
                val info = row["effort"] as? JsonObject
                val levels = (info?.get("supported_levels") as? JsonArray)?.mapNotNull {
                    Effort.from((it as? JsonPrimitive)?.content)
                }.orEmpty()
                val support = if (levels.isEmpty()) preset else {
                    val options = if (service.preset == ServicePreset.DeepSeek) listOf(Effort.None) + levels else levels
                    val default = Effort.from((info?.get("default_level") as? JsonPrimitive)?.content) ?: preset?.default
                    EffortSupport(options.distinct(), default?.takeIf { it in options })
                }
                val image = images[id]
                val output = if (router) {
                    val supported = openRouterOutput(row, modalities("output"), service.protocol) + image?.output.orEmpty()
                    supported.ifEmpty { return@mapNotNull null }
                } else modalities("output")
                ListedModel(id, capacity, support, maxInput = limit(row["max_input_tokens"]),
                    outputLimit = limit(row["max_output_tokens"]) ?: limit(provider?.get("max_completion_tokens"))
                        ?: limit(row["max_completion_tokens"]),
                    reasoning = support != null || row["reasoning"] == JsonPrimitive(true),
                    input = image?.input ?: modalities("input"),
                    output = output, maxReferences = image?.maxReferences)
            }
            val listed = parse(data, imageList)
            val extra = if (service.includesImageCatalog && !router) {
                catalog("images/models", emptyList<ListedModel>()) {
                    parse(Json.parseToJsonElement(it).jsonObject.getValue("data").jsonArray, imageList = true)
                }
            } else images.values
            if (listed.isEmpty() && extra.isEmpty()) failure?.let { throw it }
            (listed + extra).distinctBy { it.id }.sortedBy { it.id }
        } catch (e: Exception) {
            ensureActive()
            throw e.toChatFailure(service.preset)
        }
    }

    private suspend fun post(service: ChatService, body: JsonObject, diagnostics: ReplyDiagnostics?) =
        transport(diagnostics = diagnostics).use { http ->
            http.koogClient(service).use { api ->
                api.post(service.protocol.path, body, JsonObject::class, String::class)
            }
        }

    override suspend fun describeImages(
        service: ChatService, model: ChatModel, instruction: String, images: List<ByteArray>
    ): String = withContext(Dispatchers.IO) {
        val responses = service.protocol == ServiceProtocol.Responses
        fun body(url: (Int) -> String) = buildJsonObject {
            modelOptions(service, model, stream = false)
            putJsonArray(if (responses) "input" else "messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", if (responses) "input_text" else "text")
                            put("text", instruction)
                        }
                        for (i in images.indices) addJsonObject {
                            put("type", if (responses) "input_image" else "image_url")
                            if (responses) put("image_url", url(i))
                            else putJsonObject("image_url") { put("url", url(i)) }
                        }
                    }
                }
            }
        }
        try {
            modelRequest(log(), service, model.modelId, purpose, report = report) { diagnostics ->
                diagnostics?.inputImages?.addAll(images)
                diagnostics?.imageRequest(service.protocol.path, body { "image$it.png" }.toString())
                val payload = body { "data:image/png;base64," + Base64.encode(images[it]) }
                val result = Json.parseToJsonElement(post(service, payload, diagnostics)).jsonObject
                val text = if (responses) {
                    if (result["status"] != JsonPrimitive("completed")) throw ChatFailure("识图回复不完整")
                    result.getValue("output").jsonArray.map { it.jsonObject }
                        .filter { it["type"] == JsonPrimitive("message") }.flatMap { it.getValue("content").jsonArray }
                        .map { it.jsonObject }.filter { it["type"] == JsonPrimitive("output_text") }
                        .joinToString("") { it.getValue("text").jsonPrimitive.content }
                } else {
                    val choice = result.getValue("choices").jsonArray.first().jsonObject
                    if (choice["finish_reason"] != JsonPrimitive("stop")) throw ChatFailure("识图回复不完整")
                    choice.getValue("message").jsonObject["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }
                text.substringAfterLast("</think>").trim().ifBlank { throw ChatFailure("识图模型未返回正文") }
                    .also { diagnostics?.reply?.append(it) }
            }
        } catch (e: Exception) {
            ensureActive()
            throw e.toChatFailure(service.preset)
        }
    }

    override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): List<AgentCall> =
        withContext(Dispatchers.IO) {
            try {
                val payload = agentRequest(service, model, request)
                modelRequest(log(), service, model.modelId, purpose, report = report) { diagnostics ->
                    agentReply(service.protocol, request, post(service, payload, diagnostics))
                }
            } catch (e: Exception) {
                ensureActive()
                val http = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<KoogHttpClientException>().firstOrNull()
                if (request.native && http != null && toolsUnsupported(http.statusCode, http.errorBody.orEmpty())) {
                    throw ToolsUnsupported()
                }
                throw e.toChatFailure(service.preset)
            }
        }

    override suspend fun mvu(service: ChatService, model: ChatModel, parts: List<PromptPart>, format: MvuFormat): String {
        if (format == MvuFormat.Text) return super.mvu(service, model, parts, format)
        if (service.protocol == ServiceProtocol.Images) throw ChatFailure("OpenAI Images 服务不支持聊天")
        return withContext(Dispatchers.IO) {
            try {
                val request = mvuRequest(service, model, parts, format)
                modelRequest(log(), service, model.modelId, "MVU 分析") { diagnostics ->
                    mvuResult(service.protocol, format, Json.parseToJsonElement(post(service, request, diagnostics)).jsonObject)
                }
            } catch (e: Exception) {
                ensureActive()
                throw e.toChatFailure(service.preset)
            }
        }
    }

    override suspend fun stream(
        service: ChatService,
        model: ChatModel,
        parts: List<PromptPart>,
        retries: Int,
        onSent: () -> Unit,
        onText: (String) -> Unit,
        effort: Effort?,
        onReasoning: ((String) -> Unit)?
    ): Int? {
        if (service.protocol == ServiceProtocol.Images) throw ChatFailure("OpenAI Images 服务不支持聊天")
        val responses = service.protocol == ServiceProtocol.Responses
        val endpoint = if (responses) LLMCapability.OpenAIEndpoint.Responses else LLMCapability.OpenAIEndpoint.Completions
        val capabilities = buildList {
            add(LLMCapability.Completion)
            add(endpoint)
            if (model.thinking.enabled) add(LLMCapability.Thinking)
        }
        val llm = LLModel(LLMProvider.OpenAI, model.modelId, capabilities, model.capacity.toLong(), model.maxOutput.toLong())
        val level = effort.takeIf { model.thinking.enabled }
        val native = level?.let { ReasoningEffort.entries.find { value -> value.name == it.value.uppercase() } }
        val extension = level.takeIf { native == null }
        val params = if (responses) {
            val summary = if (level != null && level != Effort.None && onReasoning != null && service.preset != ServicePreset.DeepSeek)
                ReasoningSummary.AUTO else null
            val extra = buildJsonObject {
                putGeneration(model, service.protocol)
                if (extension != null) putJsonObject("reasoning") {
                    put("effort", extension.value)
                    if (summary != null) put("summary", "auto")
                }
            }
            OpenAIResponsesParams(maxTokens = model.maxOutput, store = false,
                reasoning = native?.let { ReasoningConfig(it, summary) },
                additionalProperties = extra.takeIf { it.isNotEmpty() })
        } else {
            val deepSeek = service.preset == ServicePreset.DeepSeek
            val extra = buildJsonObject {
                putGeneration(model, service.protocol)
                if (deepSeek) {
                    put("max_tokens", model.maxOutput)
                    if (level != null) putJsonObject("thinking") {
                        put("type", if (level == Effort.None) "disabled" else "enabled")
                    }
                }
                if (extension != null) put("reasoning_effort", extension.value)
            }
            OpenAIChatParams(maxTokens = model.maxOutput.takeUnless { deepSeek },
                reasoningEffort = native.takeUnless { deepSeek && level == Effort.None },
                additionalProperties = extra.takeIf { it.isNotEmpty() })
        }
        val request = prompt("chat", params) {
            for (part in parts.modelMessages()) when (part.role) {
                "system" -> system(part.text)
                "user" -> user(part.text)
                "assistant" -> assistant(part.text)
            }
        }
        val settings = OpenAIClientSettings(baseUrl = service.url,
            chatCompletionsPath = ServiceProtocol.ChatCompletions.path, responsesAPIPath = ServiceProtocol.Responses.path)
        var receivedText = false
        var retryCount = 0
        while (true) {
            try {
                val task = if (retryCount == 0) purpose else "$purpose · 重试 $retryCount"
                return modelRequest(log(), service, model.modelId, task, level, report) { diagnostics ->
                    fun deliver(text: String) {
                        receivedText = true
                        diagnostics?.reply?.append(text)
                        onText(text)
                    }
                    transport(onSent, diagnostics).use { http ->
                        val transport = http.koogClient(service)
                        val client = OpenAILLMClient(settings, StreamingClient(transport, responses, diagnostics, service.key))
                        client.use { it.executeStreaming(request, llm).collectReply(responses, ::deliver, onReasoning) }
                    }
                }
            } catch (e: Exception) {
                val failure = e.toChatFailure(service.preset)
                if (!currentCoroutineContext().isActive || receivedText || !failure.transient || retryCount >= retries) {
                    currentCoroutineContext().ensureActive()
                    throw failure
                }
                onReasoning?.invoke("")
                retryCount++
                delay(failure.retryAfterSeconds?.times(1000L) ?: (500L * retryCount))
            }
        }
    }

    private suspend fun Flow<StreamFrame>.collectReply(
        responses: Boolean, onText: (String) -> Unit, onReasoning: ((String) -> Unit)?
    ): Int? {
        var finished = false
        var hasText = false
        var hasReasoning = false
        val leading = StringBuilder()
        var inputTokens: Int? = null
        val thoughts = mutableMapOf<Int?, StringBuilder>()
        collect { frame ->
            currentCoroutineContext().ensureActive()
            when (frame) {
                is StreamFrame.TextDelta -> if (frame.text.isNotEmpty()) {
                    if (!hasText && frame.text.isBlank()) leading.append(frame.text)
                    else {
                        if (!hasText && leading.isNotEmpty()) onText(leading.toString())
                        hasText = true
                        onText(frame.text)
                    }
                }
                is StreamFrame.ReasoningDelta -> {
                    val delta = frame.text ?: frame.summary
                    if (!delta.isNullOrBlank()) hasReasoning = true
                    if (onReasoning != null && !delta.isNullOrEmpty()) {
                        thoughts.getOrPut(frame.index) { StringBuilder() }.append(delta)
                        onReasoning(delta)
                    }
                }
                is StreamFrame.ReasoningComplete -> {
                    val full = frame.content.ifEmpty { frame.summary.orEmpty() }.joinToString("\n")
                    if (full.isNotBlank()) hasReasoning = true
                    val sent = thoughts[frame.index] ?: ""
                    if (full.length > sent.length && full.startsWith(sent)) onReasoning?.invoke(full.substring(sent.length))
                }
                is StreamFrame.End -> {
                    // 保留已经显示的聊天正文，但不能让半份摘要覆盖原文。
                    when (frame.finishReason?.lowercase()) {
                        "length", "max_tokens" -> throw ChatFailure(if (hasReasoning && !hasText)
                            "仅收到思考内容，$outputLimit" else outputLimit)
                        "content_filter", "safety" -> throw ChatFailure(filteredOutput)
                    }
                    // Koog 只在 response.completed 时产生 End，该事件没有 finish_reason。
                    finished = responses || !frame.finishReason.isNullOrBlank()
                    inputTokens = frame.metaInfo.inputTokensCount
                }
                else -> Unit
            }
        }
        // 连接关闭也会结束收集，只有服务返回结束原因时才视作完整回复。
        if (!finished) throw ChatFailure("连接已中断", transient = true)
        if (!hasText) throw ChatFailure(if (hasReasoning) "模型仅返回思考内容，未输出正文" else "模型未返回正文")
        return inputTokens
    }
}
