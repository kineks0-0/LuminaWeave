package io.github.kineks0_0.luminaweave.domain.llm

import io.ktor.http.Url
import kotlin.uuid.Uuid

internal enum class ServiceProtocol(val label: String, val path: String) {
    ChatCompletions("OpenAI Chat Completions", "chat/completions"),
    Responses("OpenAI Responses", "responses"),
    Images("OpenAI Images", "images"),
    Decisions("Decisions", "decisions"),
    SystemOne("TypeSafe Jev", "systemone"),
    GeminiDecision("Google Gemini Decision", "decisions"),
    JinaDecision("Jina Decision", "decisions");

    val decisionOnly get() = this != Images && this !in chatProtocols

    // Koog 的 Responses 适配器将系统指令编码为 developer 消息。
    fun inputRole(role: String) = if (this == Responses && role == "system") "developer" else role

    companion object {
        val chatProtocols = listOf(ChatCompletions, Responses)
        fun forEndpoint(endpoint: String?) = entries.firstOrNull { endpoint?.endsWith("/${it.path}") == true }
    }
}

/** 只按官方地址匹配预设。代理服务即使使用相同的模型 ID，也沿用自定义服务的参数。 */
internal enum class ServicePreset(val baseUrl: String, val models: List<ListedModel> = emptyList(), val maxOutput: Int? = null) {
    DeepSeek(
        baseUrl = "https://api.deepseek.com",
        models = listOf("deepseek-flash", "deepseek-v4-pro").map { ListedModel(it, 1_048_576, EffortSupport.DeepSeek) },
        maxOutput = 393_216
    ),
    OpenRouter("https://openrouter.ai/api/v1"),
    OpenUncensored("https://api.openuncensored.com/v1"),
    SiliconFlowCN("https://api.siliconflow.cn/v1"),
    SiliconFlowGlobal("https://api.siliconflow.com/v1");

    val label get() = when (this) {
        SiliconFlowCN -> "硅基流动（国内站）"
        SiliconFlowGlobal -> "硅基流动（国际站）"
        else -> name
    }
    val isSiliconFlow get() = this == SiliconFlowCN || this == SiliconFlowGlobal
    val hasBuiltInBalance get() = !isSiliconFlow

    fun newService() = ChatService(Uuid.random().toString(), label, baseUrl, key = "")

    companion object {
        fun forUrl(url: String?) = when (url) {
            "${DeepSeek.baseUrl}/v1" -> DeepSeek
            "https://openuncensored.com/api/v1" -> OpenUncensored
            else -> entries.firstOrNull { url == it.baseUrl }
        }
    }
}

internal enum class DecisionProvider(val url: String, val protocol: ServiceProtocol, vararg val ids: String) {
    TypeSafe("https://api.typesafe.ai/v1", ServiceProtocol.SystemOne, "jev-latest"),
    Google("https://generativelanguage.googleapis.com/v1beta", ServiceProtocol.GeminiDecision, "gemini-decision-2", "gemini-decision-1"),
    Jina("https://api.jina.ai/v1", ServiceProtocol.JinaDecision, "jina-decision-v1");

    fun service() = ChatService(Uuid.random().toString(), name, url, "", requiresKey = true, protocol = protocol)
}

internal class ChatService(
    val id: String,
    val name: String,
    val url: String,
    credential: Lazy<String>,
    val requiresKey: Boolean,
    val preset: ServicePreset? = ServicePreset.forUrl(url),
    val protocol: ServiceProtocol = ServiceProtocol.ChatCompletions,
    val balanceRule: BalanceRule? = null
) {
    constructor(
        id: String, name: String, url: String, key: String,
        requiresKey: Boolean = key.isNotEmpty(),
        preset: ServicePreset? = ServicePreset.forUrl(url),
        protocol: ServiceProtocol = ServiceProtocol.ChatCompletions,
        balanceRule: BalanceRule? = null
    ) : this(id, name, url, lazyOf(key), requiresKey, preset, protocol, balanceRule)

    val key by credential
    // 更换服务配置时会创建新的 ChatService。
    val balance by lazy { if ((preset?.hasBuiltInBalance == true || balanceRule != null) && key.isNotBlank()) ServiceBalance() else null }
    val jsonOnlyModels = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    val imageSizes = java.util.Collections.synchronizedMap(mutableMapOf<Pair<String, Boolean>, Set<String>>())
    val needsKey get() = (requiresKey || preset != null) && key.isBlank()
    val decisionProvider get() = DecisionProvider.entries.find { it.url == url && it.protocol == protocol }
    val includesImageCatalog get() = protocol in ServiceProtocol.chatProtocols &&
        (preset == ServicePreset.OpenRouter || preset == ServicePreset.OpenUncensored)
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
        .removeSuffix("/decisions").removeSuffix("/systemone")
    if (ServicePreset.forUrl(base) != null) return base
    if (base.any { it.isWhitespace() || it in "?#\\" }) return null
    val url = runCatching { Url(base) }.getOrNull() ?: return null
    if (url.host.isBlank() || url.user != null || url.password != null) return null
    val localHttp = base.startsWith("http://") && url.host in listOf("127.0.0.1", "localhost")
    if (!base.startsWith("https://") && !localHttp) return null
    return if (base == raw && url.encodedPath.trim('/').isEmpty()) "$base/v1" else base
}
