package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import kotlin.time.TimeSource

internal class ReplyDiagnostics(protocol: ServiceProtocol, model: String, effort: Effort?) : Interceptor {
    private val started = TimeSource.Monotonic.markNow()
    private val request = Buffer()
    private val response = Buffer()
    val reply = StringBuilder()
    val inputImages = mutableListOf<ByteArray>()
    var outputImage: ByteArray? = null
    val elapsed get() = started.elapsedNow().inWholeMilliseconds
    private var firstText: Long? = null
    private var firstThought: Long? = null
    private val values = linkedMapOf("protocol" to protocol.label)
    private val fields = linkedSetOf<String>()

    init {
        if (model.isNotEmpty()) values["requestModel"] = model
        if (effort != null) values["requestEffort"] = effort.value
    }

    // 只复制正文，不读取鉴权头。响应随调用方读取，避免阻塞流式输出。
    override fun intercept(chain: Interceptor.Chain): Response {
        val call = chain.request()
        values["endpoint"] = "${call.method} ${call.url.encodedPath}"
        if (call.method == "GET") request.writeUtf8("GET ${call.url.encodedPath}" +
            (call.url.encodedQuery?.let { "?$it" } ?: ""))
        // 带图请求已经写入图片占位符，避免再记录整份 Base64。
        if (inputImages.isEmpty()) call.body?.takeUnless { it.isOneShot() }?.writeTo(request)
        val result = chain.proceed(call)
        values["status"] = result.code.toString()
        val body = result.body
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = super.read(sink, byteCount)
                if (count > 0) sink.copyTo(response, sink.size - count, count)
                return count
            }
        }
        return result.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    fun imageRequest(path: String, body: String) {
        values["endpoint"] = "POST $path"
        request.writeUtf8(body)
    }

    fun imageResponse(status: Int, body: String) {
        values["status"] = status.toString()
        response.writeUtf8(body)
    }

    fun record(data: String) {
        if (!data.startsWith('{')) return
        val event = Json.parseToJsonElement(data).jsonObject
        val response = event["response"] as? JsonObject ?: event
        val choice = (response["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val delta = choice?.get("delta") as? JsonObject
        val usage = response["usage"] as? JsonObject
        fun save(key: String, value: JsonElement?) {
            (value as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { values[key] = it }
        }
        save("model", response["model"])
        save("effort", response["reasoning_effort"] ?: (response["reasoning"] as? JsonObject)?.get("effort")
            ?: choice?.get("reasoning_effort") ?: delta?.get("reasoning_effort"))
        save("finish", choice?.get("finish_reason") ?: response["status"])
        if (usage != null) {
            save("input", usage["prompt_tokens"] ?: usage["input_tokens"])
            save("output", usage["completion_tokens"] ?: usage["output_tokens"])
            val input = (usage["prompt_tokens_details"] ?: usage["input_tokens_details"]) as? JsonObject
            save("cached", input?.get("cached_tokens") ?: usage["prompt_cache_hit_tokens"] ?: usage["cache_read_input_tokens"])
            save("cacheMiss", usage["prompt_cache_miss_tokens"])
            save("cacheWrite", input?.get("cache_write_tokens") ?: usage["cache_creation_input_tokens"] ?: input?.get("cache_creation_tokens"))
            val details = (usage["completion_tokens_details"] ?: usage["output_tokens_details"]) as? JsonObject
            save("reasoningTokens", details?.get("reasoning_tokens"))
        }
        val type = (event["type"] as? JsonPrimitive)?.contentOrNull
        val content = if (type == "response.output_text.delta") event["delta"] else delta?.get("content")
        if (firstText == null && !(content as? JsonPrimitive)?.contentOrNull.isNullOrEmpty())
            firstText = started.elapsedNow().inWholeMilliseconds
        if (delta != null) {
            for ((key, value) in delta) {
                if (key.startsWith("reasoning") && key != "reasoning_effort" && value !is JsonNull && value != JsonPrimitive(""))
                    fields.add(key)
            }
        }
        if (type != null && type.startsWith("response.reasoning")) fields.add(type)
        if ((event["item"] as? JsonObject)?.get("type") == JsonPrimitive("reasoning")) fields.add("item.reasoning")
        if (firstThought == null && firstText == null && fields.isNotEmpty())
            firstThought = started.elapsedNow().inWholeMilliseconds
    }

    fun result(key: String, error: String? = null): RequestTrace {
        val total = elapsed
        fun redact(text: String) = if (key.isEmpty()) text else text.replace(key, "[已隐藏]")
        val raw = response.readUtf8()
        if (raw.startsWith('{') && "requestModel" in values) {
            val _ = runCatching { record(raw) }
        }
        val overview = buildJsonObject {
            for ((name, value) in values) put(name, redact(value))
            if (fields.isNotEmpty()) put("fields", fields.joinToString(", "))
            if (error != null) put("error", redact(error))
            put("totalMs", total)
            firstText?.let { put("firstTextMs", it) }
            firstThought?.let { put("thinkingMs", (firstText ?: total) - it) }
            val output = values["output"]?.toLongOrNull()
            if (output != null && total > 0) put("tokensPerSecond", output * 1000 / total)
        }
        return RequestTrace(overview.toString(), redact(request.readUtf8()), redact(raw), redact(reply.toString()))
    }
}
