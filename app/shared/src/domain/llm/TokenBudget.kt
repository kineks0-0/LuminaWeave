package io.github.kineks0_0.luminaweave.domain.llm

import com.knuddels.jtokkit.Encodings
import com.knuddels.jtokkit.api.EncodingType
import com.knuddels.jtokkit.api.ModelType
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.platform.getPlatform

internal fun knownCapacity(id: String) = ModelType.values().firstOrNull { it.getName() == id }?.maxContextLength

/** encoding 为空时，预览将输入用量标为估算。 */
internal data class TokenCount(val total: Int, val encoding: String?)

private val encodings by lazy { Encodings.newLazyEncodingRegistry() }

internal fun countInput(model: String, parts: List<PromptPart>): TokenCount {
    // 正文按模型分词。聊天格式的开销按每次请求 3 个、每条消息 4 个 Token 预留。
    val overhead = 3 + 4 * parts.size
    val type = encodingFor(model)
    if (type == null) return TokenCount(overhead + parts.sumOf { estimateText(it.text) }, null)

    val encoding = encodings.getEncoding(type)
    val content = parts.sumOf { encoding.countTokensOrdinary(it.text) }
    return TokenCount(overhead + content, type.name.lowercase())
}

private fun encodingFor(model: String): EncodingType? {
    if (!getPlatform().supportsTokenizer) return null
    // 兼容服务的模型名可能带有厂商前缀或版本后缀。
    val family = model.substringAfterLast('/').lowercase()
    fun matches(vararg ids: String) = ids.any { family == it || family.startsWith("$it-") }
    return when {
        matches("gpt-4o", "gpt-4.1", "gpt-4.5", "gpt-5", "o1", "o3", "o4-mini") -> EncodingType.O200K_BASE
        matches("gpt-4", "gpt-3.5-turbo", "gpt-35-turbo") -> EncodingType.CL100K_BASE
        else -> null
    }
}

// ASCII 每四个字符估一个 Token，其他字符按 UTF-16 代码单元计数。
private fun estimateText(text: String): Int {
    val ascii = text.count { it.code < 128 }
    return (ascii + 3) / 4 + (text.length - ascii)
}
