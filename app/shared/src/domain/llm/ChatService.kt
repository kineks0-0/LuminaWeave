package io.github.kineks0_0.luminaweave.domain.llm

import io.ktor.http.Url
import kotlin.uuid.Uuid

internal enum class ServiceProtocol(val label: String, val path: String) {
    ChatCompletions("OpenAI Chat Completions", "chat/completions"),
    Responses("OpenAI Responses", "responses"),
    Images("OpenAI Images", "images");

    // Koog 的 Responses 适配器将系统指令编码为 developer 消息。
    fun inputRole(role: String) = if (this == Responses && role == "system") "developer" else role

    companion object {
        val chatProtocols = listOf(ChatCompletions, Responses)
        fun forEndpoint(endpoint: String?) = entries.firstOrNull { endpoint?.endsWith("/${it.path}") == true }
    }
}

/** 只按官方地址匹配预设。代理服务即使使用相同的模型 ID，也沿用自定义服务的参数。 */
internal enum class ServicePreset(val baseUrl: String, val models: List<ListedModel>, val maxOutput: Int) {
    DeepSeek(
        baseUrl = "https://api.deepseek.com",
        models = listOf("deepseek-flash", "deepseek-v4-pro").map { ListedModel(it, 1_048_576, EffortSupport.DeepSeek) },
        maxOutput = 393_216
    );

    fun newService() = ChatService(Uuid.random().toString(), name, baseUrl, key = "")

    companion object {
        fun forUrl(url: String?) = entries.firstOrNull { url == it.baseUrl || url == "${it.baseUrl}/v1" }
    }
}

internal class ChatService(
    val id: String,
    val name: String,
    val url: String,
    credential: Lazy<String>,
    val requiresKey: Boolean,
    val preset: ServicePreset? = ServicePreset.forUrl(url),
    val protocol: ServiceProtocol = ServiceProtocol.ChatCompletions
) {
    constructor(
        id: String, name: String, url: String, key: String,
        requiresKey: Boolean = key.isNotEmpty(),
        preset: ServicePreset? = ServicePreset.forUrl(url),
        protocol: ServiceProtocol = ServiceProtocol.ChatCompletions
    ) : this(id, name, url, lazyOf(key), requiresKey, preset, protocol)

    val key by credential
    val needsKey get() = (requiresKey || preset != null) && key.isBlank()
    val imageEndpoint get() = "${url.trimEnd('/').withoutImagePath()}/images"
    val endpoint get() = if (protocol == ServiceProtocol.Images) imageEndpoint else "$url/${protocol.path}"

    companion object {
        fun openAIImages() = ChatService(Uuid.random().toString(), ServiceProtocol.Images.label,
            "https://api.openai.com/v1", "", requiresKey = true, protocol = ServiceProtocol.Images)
    }
}

private val imagePaths = listOf("/images/generations", "/images/edits", "/images/models", "/images")

internal fun String.withoutImagePath(): String {
    val path = substringAfter("://").substringAfter('/', "")
    val suffix = imagePaths.firstOrNull { "/$path".endsWith(it) } ?: return this
    return removeSuffix(suffix)
}

/** 保留厂商的官方路径。自定义服务只填主机时补上 /v1。 */
internal fun serviceUrl(input: String): String? {
    val raw = input.trim().trimEnd('/')
    val base = raw.withoutImagePath().removeSuffix("/chat/completions").removeSuffix("/responses")
    if (ServicePreset.forUrl(base) != null) return base
    if (base.any { it.isWhitespace() || it in "?#\\" }) return null
    val url = runCatching { Url(base) }.getOrNull() ?: return null
    if (url.host.isBlank() || url.user != null || url.password != null) return null
    val localHttp = base.startsWith("http://") && url.host in listOf("127.0.0.1", "localhost")
    if (!base.startsWith("https://") && !localHttp) return null
    return if (base == raw && url.encodedPath.trim('/').isEmpty()) "$base/v1" else base
}
