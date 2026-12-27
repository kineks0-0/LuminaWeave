package io.github.kineks0_0.luminaweave.domain.llm

import kotlinx.serialization.json.*

internal enum class SamplingParameter(
    val key: String, val label: String, val range: ClosedFloatingPointRange<Double>
) {
    Temperature("temperature", "温度", 0.0..2.0),
    TopP("top_p", "Top P", 0.0..1.0),
    Frequency("frequency_penalty", "频率惩罚", -2.0..2.0),
    Presence("presence_penalty", "存在惩罚", -2.0..2.0);

    fun supported(protocol: ServiceProtocol) =
        protocol == ServiceProtocol.ChatCompletions || this == Temperature || this == TopP

    companion object {
        val byKey = entries.associateBy { it.key }
    }
}

private val requestFields = setOf(
    "model", "messages", "input", "stream", "stream_options", "store",
    "max_tokens", "max_output_tokens", "max_completion_tokens", "reasoning", "reasoning_effort", "thinking",
    "tools", "tool_choice", "response_format", "text"
)

internal fun customParameterError(key: String, existing: Set<String>): String? = when {
    key.isBlank() -> "请输入参数名"
    key in requestFields || key in SamplingParameter.byKey -> "与内置参数重名"
    key in existing -> "参数名已存在"
    else -> null
}

// JsonTreeReader 也会将未加引号的普通文本解析成字面量。
private val jsonNumber = Regex("""-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?(?:[eE][+-]?[0-9]+)?""")

private fun JsonElement.validValue(): Boolean = when (this) {
    is JsonArray -> all { it.validValue() }
    is JsonObject -> values.all { it.validValue() }
    is JsonPrimitive -> isString || this == JsonNull || content == "true" || content == "false" || jsonNumber.matches(content)
}

internal fun customParameterValue(text: String): JsonElement? =
    runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { it.validValue() }

internal fun JsonObjectBuilder.putGeneration(model: ChatModel, protocol: ServiceProtocol) {
    for ((key, value) in model.generation) {
        if (key !in requestFields && SamplingParameter.byKey[key]?.supported(protocol) != false) put(key, value)
    }
}
