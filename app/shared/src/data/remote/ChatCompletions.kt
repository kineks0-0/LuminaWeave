package io.github.kineks0_0.luminaweave.data.remote

import ai.koog.http.client.KoogHttpClient
import ai.koog.http.client.KoogHttpClientException
import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAIResponsesParams
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.streaming.IncompleteStreamException
import ai.koog.prompt.streaming.StreamFrame
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.EffortSupport
import io.github.kineks0_0.luminaweave.domain.llm.ListedModel
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.io.IOException
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.EventListener
import kotlin.reflect.KClass

// Koog 1.4 的枚举读不了 xhigh、max 等回显值。只去掉 Responses 回显的请求配置，保留输出和用量。
private class ResponsesClient(private val client: KoogHttpClient) : KoogHttpClient by client {
    override fun <T : Any, R : Any, O : Any> sse(
        path: String, requestBody: T, requestBodyType: KClass<T>, dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R, processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>, headers: Map<String, String>
    ): Flow<O> = client.sse(path, requestBody, requestBodyType, dataFilter,
        { data -> decodeStreamingResponse(withoutEcho(data)) }, processStreamingChunk, parameters, headers)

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
    // Responses 的输出截断和流提前关闭都会缺少完成事件。
    if (causes.any { it is IncompleteStreamException }) {
        return ChatFailure("回复不完整，请检查模型的最大输出或网络连接后重试")
    }
    val http = causes.filterIsInstance<KoogHttpClientException>().firstOrNull()
    val body = http?.errorBody.orEmpty().lowercase()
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

internal object ChatCompletions : ChatClient {
    private fun transport(onSent: () -> Unit = {}) = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                retryOnConnectionFailure(false)
                eventListener(object : EventListener() {
                    // 请求体写完后才记入“上次请求”，连接失败时保留之前的快照。
                    override fun requestBodyEnd(call: Call, byteCount: Long) = onSent()
                })
            }
        }
    }

    private fun HttpClient.koogClient(service: ChatService): KtorKoogHttpClient {
        val headers = if (service.key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${service.key}")
        return KtorKoogHttpClient.Factory(this).create(
            clientName = "LuminaWeave", baseUrl = service.url, headers = headers,
            connectTimeoutMillis = 15_000, socketTimeoutMillis = 120_000,
            json = Json { ignoreUnknownKeys = true }
        )
    }

    override suspend fun models(service: ChatService): List<ListedModel> = withContext(Dispatchers.IO) {
        try {
            val body = transport().use { client ->
                client.koogClient(service).use { it.get("models", String::class) }
            }
            Json.parseToJsonElement(body).jsonObject.getValue("data").jsonArray.mapNotNull {
                val row = it.jsonObject
                val id = row["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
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
                val modalities = row["input_modalities"] ?: (row["architecture"] as? JsonObject)?.get("input_modalities")
                ListedModel(id, capacity, support, maxInput = limit(row["max_input_tokens"]),
                    outputLimit = limit(row["max_output_tokens"]) ?: limit(provider?.get("max_completion_tokens"))
                        ?: limit(row["max_completion_tokens"]),
                    reasoning = support != null || row["reasoning"] == JsonPrimitive(true),
                    images = (modalities as? JsonArray)?.contains(JsonPrimitive("image")) == true)
            }.distinctBy { it.id }.sortedBy { it.id }
        } catch (e: Exception) {
            ensureActive()
            throw e.toChatFailure(service.preset)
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
        val responses = service.protocol == ServiceProtocol.Responses
        val endpoint = if (responses) LLMCapability.OpenAIEndpoint.Responses else LLMCapability.OpenAIEndpoint.Completions
        val llm = LLModel(LLMProvider.OpenAI, model.modelId, listOf(LLMCapability.Completion, endpoint),
            model.capacity.toLong(), model.maxOutput.toLong())
        val params = when {
            // 每次发送当前分支的完整上下文，不在服务端串联历史响应。
            responses -> OpenAIResponsesParams(maxTokens = model.maxOutput, store = false,
                additionalProperties = effort?.let { level ->
                    mapOf("reasoning" to buildJsonObject {
                        put("effort", level.value)
                        if (level != Effort.None && onReasoning != null && service.preset == null) put("summary", "auto")
                    })
                })
            service.preset == ServicePreset.DeepSeek -> OpenAIChatParams(additionalProperties = buildJsonObject {
                put("max_tokens", model.maxOutput)
                if (effort != null) {
                    putJsonObject("thinking") { put("type", if (effort == Effort.None) "disabled" else "enabled") }
                    if (effort != Effort.None) put("reasoning_effort", effort.value)
                }
            })
            else -> OpenAIChatParams(maxTokens = model.maxOutput,
                additionalProperties = effort?.let { mapOf("reasoning_effort" to JsonPrimitive(it.value)) })
        }
        val request = prompt("chat", params) {
            for (part in parts) when (part.role) {
                "system" -> system(part.text)
                "user" -> user(part.text)
                "assistant" -> assistant(part.text)
            }
        }
        val settings = OpenAIClientSettings(baseUrl = service.url,
            chatCompletionsPath = ServiceProtocol.ChatCompletions.path, responsesAPIPath = ServiceProtocol.Responses.path)
        var receivedText = false
        fun deliver(text: String) {
            receivedText = true
            onText(text)
        }

        var retryCount = 0
        transport(onSent).use { http ->
            while (true) {
                try {
                    val transport = http.koogClient(service)
                    val client = OpenAILLMClient(settings, if (responses) ResponsesClient(transport) else transport)
                    val inputTokens = client.use { it.executeStreaming(request, llm).collectReply(responses, ::deliver, onReasoning) }
                    if (!receivedText) throw ChatFailure("模型未返回正文")
                    return inputTokens
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    val failure = e.toChatFailure(service.preset)
                    // 收到正文后重试会把两次生成的文本拼到一起，只允许在首段之前自动重试。
                    if (receivedText || !failure.transient || retryCount >= retries) throw failure
                    onReasoning?.invoke("")
                    retryCount++
                    delay(500L * retryCount)
                }
            }
        }
    }

    private suspend fun Flow<StreamFrame>.collectReply(
        responses: Boolean, onText: (String) -> Unit, onReasoning: ((String) -> Unit)?
    ): Int? {
        var finished = false
        var inputTokens: Int? = null
        val thoughts = mutableMapOf<Int?, StringBuilder>()
        collect { frame ->
            currentCoroutineContext().ensureActive()
            when (frame) {
                is StreamFrame.TextDelta -> if (frame.text.isNotEmpty()) onText(frame.text)
                is StreamFrame.ReasoningDelta -> if (onReasoning != null) {
                    val delta = frame.text ?: frame.summary
                    if (!delta.isNullOrEmpty()) {
                        thoughts.getOrPut(frame.index) { StringBuilder() }.append(delta)
                        onReasoning(delta)
                    }
                }
                is StreamFrame.ReasoningComplete -> if (onReasoning != null) {
                    val full = frame.content.ifEmpty { frame.summary.orEmpty() }.joinToString("\n")
                    val sent = thoughts[frame.index] ?: ""
                    if (full.length > sent.length && full.startsWith(sent)) onReasoning(full.substring(sent.length))
                }
                is StreamFrame.End -> {
                    // 保留已经显示的聊天正文，但不能让半份摘要覆盖原文。
                    if (frame.finishReason == "length") {
                        throw ChatFailure("输出已达上限，请调高模型的最大输出后重试")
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
        return inputTokens
    }
}
