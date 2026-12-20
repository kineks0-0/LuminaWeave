package io.github.kineks0_0.luminaweave.domain.llm

internal data class ListedModel(
    val id: String,
    val capacity: Int? = null,
    val effort: EffortSupport? = null,
    val maxInput: Int? = null,
    val outputLimit: Int? = null,
    val reasoning: Boolean = false,
    val images: Boolean = false
) {
    fun initialThinking() = Thinking(effort, enabled = reasoning || effort != null)

    fun withDefaults(other: ListedModel?) = if (other == null) this else copy(
        capacity = capacity ?: other.capacity,
        effort = effort ?: other.effort,
        maxInput = maxInput ?: other.maxInput,
        outputLimit = outputLimit ?: other.outputLimit,
        reasoning = reasoning || other.reasoning,
        images = images || other.images
    )
}

internal const val EstimatedCapacity = 8192

internal fun recommendedOutput(capacity: Int, outputLimit: Int?) =
    minOf((capacity / 4).coerceAtLeast(1), 32_000, outputLimit ?: Int.MAX_VALUE)

internal fun inputBudget(capacity: Int, output: Int, maxInput: Int?) =
    minOf(capacity - output, maxInput ?: Int.MAX_VALUE)

internal enum class TokenUnit(val size: Int) {
    K(1_000), M(1_000_000);

    fun format(tokens: Int): String {
        if (tokens < 1_000) return "$tokens Token"
        val value = tokens / size
        val digits = (tokens % size).toString().padStart(if (this == K) 3 else 6, '0').trimEnd('0')
        return if (digits.isEmpty()) "$value$name" else "$value.$digits$name"
    }
}

/** id 标识本地配置，modelId 是发送给服务的模型名。不同服务可以使用相同的模型名。 */
internal data class ChatModel(
    val id: String,
    val serviceId: String,
    val modelId: String,
    val capacity: Int,
    val maxOutput: Int,
    val thinking: Thinking = Thinking(),
    val maxInput: Int? = null,
    val outputLimit: Int? = null,
    val estimated: Boolean = false,
    val tokenizer: String? = null
) {
    val inputLimit get() = inputBudget(capacity, maxOutput, maxInput)

    // 调档只对新任务生效，已提交的请求继续使用原来的强度。
    fun matchesExceptThinking(other: ChatModel?) = this === other || this == other?.copy(thinking = thinking)
}
