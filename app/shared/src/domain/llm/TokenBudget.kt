package io.github.kineks0_0.luminaweave.domain.llm

import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPrefix
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.platform.getPlatform

// 仅在服务和模型目录都未提供容量时使用。
internal fun knownCapacity(id: String) = when (id) {
    "gpt-4" -> 8192
    "gpt-4o", "gpt-4o-mini", "gpt-4-turbo" -> 128000
    "gpt-4-32k" -> 32768
    "gpt-3.5-turbo", "gpt-3.5-turbo-16k" -> 16385
    "text-davinci-003", "text-davinci-002" -> 4097
    "text-davinci-001", "text-curie-001", "text-babbage-001", "text-ada-001",
    "davinci", "curie", "babbage", "ada" -> 2049
    "code-davinci-002", "code-davinci-001" -> 8001
    "code-cushman-002", "code-cushman-001", "cushman-codex" -> 2048
    "davinci-codex" -> 4096
    "text-davinci-edit-001", "code-davinci-edit-001" -> 3000
    "text-embedding-ada-002", "text-embedding-3-small", "text-embedding-3-large" -> 8191
    "text-similarity-davinci-001", "text-similarity-curie-001", "text-similarity-babbage-001",
    "text-similarity-ada-001", "text-search-davinci-doc-001", "text-search-curie-doc-001",
    "text-search-babbage-doc-001", "text-search-ada-doc-001", "code-search-babbage-code-001",
    "code-search-ada-code-001" -> 2046
    else -> null
}

internal enum class TokenResource(val id: String, val label: String, val repo: String, val revision: String, val sizeBytes: Int) {
    Cl100k("cl100k_base", "OpenAI · cl100k_base", "Xenova/gpt-4", "1d9f1f1b1fae88c0e4df1dab0a397f8de6229075", 4_233_780),
    O200k("o200k_base", "OpenAI · o200k_base", "Xenova/gpt-4o", "7956d98f2a83b2751a98ea7136fdf7fe6cf54e69", 9_729_051),
    DeepSeekV3("deepseek-v3", "DeepSeek V3", "deepseek-ai/DeepSeek-V3", "e815299b0bcbac849fa540c768ef21845365c9eb", 7_847_652),
    DeepSeekR1("deepseek-r1", "DeepSeek R1", "deepseek-ai/DeepSeek-R1", "56d4cbbb4d29f4355bab4b9a39ccb717a14ad5ad", 7_847_602),
    DeepSeekV4("deepseek-v4", "DeepSeek V4", "deepseek-ai/DeepSeek-V4-Flash", "60d8d70770c6776ff598c94bb586a859a38244f1", 6_367_146),
    Qwen3("qwen3", "Qwen3", "Qwen/Qwen3-8B", "b968826d9c46dd6066d109eabc6255188de91218", 11_422_654),
    Qwen35("qwen3.5", "Qwen3.5", "Qwen/Qwen3.5-9B", "c202236235762e1c871ad0ccb60c8ee5ba337b9a", 12_807_982);

    val sizeMiB get() = kotlin.math.round(sizeBytes * 10.0 / 1_048_576) / 10
}

internal fun tokenResource(model: String, selected: String? = null): TokenResource? {
    if (!getPlatform().supportsTokenizer) return null
    if (selected != null) return TokenResource.entries.find { it.id == selected }
    val family = model.substringAfterLast('/').lowercase()
    fun matches(vararg ids: String) = ids.any { family == it || family.startsWith("$it-") }
    return when {
        matches("gpt-4o", "gpt-4.1", "gpt-4.5", "gpt-5", "o1", "o3", "o4-mini") -> TokenResource.O200k
        matches("gpt-4", "gpt-3.5-turbo", "gpt-35-turbo") -> TokenResource.Cl100k
        matches("deepseek-v4", "deepseek-flash") -> TokenResource.DeepSeekV4
        matches("deepseek-v3", "deepseek-chat") -> TokenResource.DeepSeekV3
        matches("deepseek-r1-distill") -> null
        matches("deepseek-r1", "deepseek-reasoner") -> TokenResource.DeepSeekR1
        matches("qwen3") -> TokenResource.Qwen3
        matches("qwen3.5") -> TokenResource.Qwen35
        else -> null
    }
}

internal data class TokenCount(val total: Int, val encoding: String?)

internal class InputBudget(val counts: List<Int>, val messages: List<Int>, val fixed: Int, val encoding: String?) {
    val total = counts.sum() + fixed
    val historyTags = total - fixed - messages.sum()
}

internal fun List<PromptPart>.inputBudget(model: ChatModel?): InputBudget {
    val fixed = countInput(model, emptyList())
    val messages = map { part ->
        val plain = if (part.purpose == PromptPurpose.History) part.copy(purpose = PromptPurpose.Fixed) else part
        countInput(model, listOf(plain)).total - fixed.total
    }
    // 对比时单算历史标签，避免续聊时把原有标签计入新增回复。
    val first = indexOfFirst { it.purpose == PromptPurpose.History }
    val counts = if (first < 0) messages else {
        val tags = countInput(model, listOf(this[first])).total - fixed.total - messages[first]
        messages.mapIndexed { i, tokens -> if (budgetPart(i).purpose == PromptPurpose.History) tokens + tags else tokens }
    }
    return InputBudget(counts, messages, fixed.total, fixed.encoding)
}

/** 逐条统计时，把每段历史的两条系统消息都计入末条，倒序保留历史时也只计一次。 */
internal fun List<PromptPart>.budgetPart(index: Int): PromptPart {
    val part = this[index]
    return if (part.purpose == PromptPurpose.History && getOrNull(index + 1)?.purpose == PromptPurpose.History)
        part.copy(purpose = PromptPurpose.Fixed) else part
}

internal fun countInput(model: ChatModel?, parts: List<PromptPart>) =
    countInput(model?.modelId.orEmpty(), parts, model?.tokenizer)

// 聊天格式的开销按每次请求 3 个、每条消息 4 个 Token 预留。
internal fun countInput(model: String, parts: List<PromptPart>, selected: String? = null) =
    countMessages(model, parts.modelMessages(), selected, requestOverhead = 3)

// 前缀已经包含实际匹配的历史标签，不再补齐结束标签或整次请求的开销。
internal fun PromptPrefix.estimateTokens(model: ChatModel) =
    countMessages(model.modelId, messages, model.tokenizer, requestOverhead = 0).total

private fun countMessages(model: String, messages: List<PromptPart>, selected: String?, requestOverhead: Int): TokenCount {
    val overhead = requestOverhead + 4 * messages.size
    val resource = tokenResource(model, selected)
    if (resource != null) {
        val content = Tokenizers.count(resource, messages)
        if (content != null) return TokenCount(overhead + content, resource.id)
    }
    return TokenCount(overhead + messages.sumOf { estimateText(it.text) }, null)
}

// ASCII 每四个字符估一个 Token，其他字符按 UTF-16 代码单元计数。
private fun estimateText(text: String): Int {
    val ascii = text.count { it.code < 128 }
    return (ascii + 3) / 4 + (text.length - ascii)
}
