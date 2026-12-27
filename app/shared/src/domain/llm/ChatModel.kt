package io.github.kineks0_0.luminaweave.domain.llm

import kotlinx.serialization.json.JsonObject

internal enum class Modality(val label: String) {
    Text("文本"), Image("图片"), Audio("音频"), Decisions("判别");

    companion object {
        fun parse(values: Iterable<String>) = entries.filterTo(linkedSetOf()) { it.name.lowercase() in values }
            .takeIf { it.isNotEmpty() }
    }
}

internal data class Modalities(
    val input: Set<Modality> = setOf(Modality.Text),
    val output: Set<Modality> = setOf(Modality.Text),
    val maxReferences: Int? = null
) {
    val chat get() = Modality.Text in input && Modality.Text in output
    val decisions get() = Modality.Text in input && Modality.Decisions in output
    val draw get() = Modality.Text in input && Modality.Image in output
    val edit get() = Modality.Image in input && Modality.Image in output
    fun supportsImage(withImages: Boolean? = null) = when (withImages) {
        true -> edit
        false -> draw
        null -> draw || edit
    }
    val label get() = input.joinToString("、") { it.label } + " → " + output.joinToString("、") { it.label }

    fun encode() = listOf(input, output).joinToString(">") { set -> set.joinToString(",") { it.name.lowercase() } } +
        (maxReferences?.let { ">$it" } ?: "")

    companion object {
        fun decode(value: String?): Modalities {
            if (value == null) return Modalities()
            val parts = value.split('>')
            return Modalities(requireNotNull(Modality.parse(parts[0].split(','))),
                requireNotNull(Modality.parse(parts[1].split(','))), parts.getOrNull(2)?.toIntOrNull())
        }
    }
}

internal data class ListedModel(
    val id: String,
    val capacity: Int? = null,
    val effort: EffortSupport? = null,
    val maxInput: Int? = null,
    val outputLimit: Int? = null,
    val reasoning: Boolean = false,
    val input: Set<Modality>? = null,
    val output: Set<Modality>? = null,
    val maxReferences: Int? = null
) {
    val modalities get() = Modalities(input ?: setOf(Modality.Text), output ?: setOf(Modality.Text), maxReferences)
    fun initialThinking() = Thinking(effort, enabled = reasoning || effort != null)

    fun withDefaults(other: ListedModel?) = if (other == null) this else copy(
        capacity = capacity ?: other.capacity,
        effort = effort ?: other.effort,
        maxInput = maxInput ?: other.maxInput,
        outputLimit = outputLimit ?: other.outputLimit,
        reasoning = reasoning || other.reasoning,
        input = input ?: other.input,
        output = output ?: other.output,
        maxReferences = maxReferences ?: other.maxReferences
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

internal fun defaultModelName(modelId: String) = modelId.split('/').joinToString("/") { part ->
    part.split('-', ' ').filter(String::isNotEmpty).joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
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
    val tokenizer: String? = null,
    val modalities: Modalities = Modalities(),
    val generation: JsonObject = JsonObject(emptyMap())
) {
    val inputLimit get() = inputBudget(capacity, maxOutput, maxInput)

    // 调档只对新任务生效，已提交的请求继续使用原来的强度。
    fun matchesExceptThinking(other: ChatModel?) = this === other || this == other?.copy(thinking = thinking)
}
