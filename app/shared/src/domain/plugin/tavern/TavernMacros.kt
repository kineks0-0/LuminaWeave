package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import kotlinx.serialization.json.*

private val variableRead = Regex(
    """\{\{(format|get)_(message|chat|character|preset|global)_variable(_quoted)?::([^{}]*?)\}\}""", RegexOption.IGNORE_CASE
)
private val pathPart = Regex("""\["((?:\\.|[^"\\])*)"]|\['((?:\\.|[^'\\])*)']|[^.\[\]]+""")

private fun JsonObject.read(path: String): JsonElement {
    val key = path.trim().replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&amp;", "&")
    this[key]?.let { return it }
    var current: JsonElement = this
    for (part in pathPart.findAll(key)) {
        val node = current
        val field = part.groups[1]?.value ?: part.groups[2]?.value ?: part.value
        current = when (node) {
            is JsonObject -> node[field]
            is JsonArray -> field.toIntOrNull()?.let { node.getOrNull(it) }
            else -> null
        } ?: return JsonNull
    }
    return current
}

private fun JsonElement.visible(): JsonElement = when (this) {
    is JsonObject -> JsonObject(filterKeys { !it.startsWith('$') }.mapValues { it.value.visible() })
    is JsonArray -> JsonArray(map { it.visible() })
    else -> this
}

// 变量只包含 JSON 类型。多行和易被 YAML 当作其他类型的字符串使用双引号。
private val plain = Regex("""[\p{L}_][\p{L}\p{N}_ ./-]*""")
private fun String.yamlString(quoted: Boolean = false): String {
    if (!quoted && matches(plain) && !endsWith(' ') && lowercase() !in setOf("null", "true", "false", "yes", "no", "on", "off")) return this
    return JsonPrimitive(this).toString()
}

private fun JsonElement.yaml(quoted: Boolean, indent: String = ""): String {
    fun child(prefix: String, value: JsonElement): String {
        val nested = value is JsonObject && value.isNotEmpty() || value is JsonArray && value.isNotEmpty()
        return prefix + (if (nested) "\n" else " ") + value.yaml(quoted, indent + "  ")
    }
    return when (this) {
        is JsonObject -> if (isEmpty()) "{}" else entries.joinToString("\n") { (key, value) ->
            child(indent + key.yamlString() + ":", value)
        }
        is JsonArray -> if (isEmpty()) "[]" else joinToString("\n") { child("$indent-", it) }
        is JsonPrimitive -> if (isString) content.yamlString(quoted) else toString()
    }
}

internal fun expandTavernVariables(text: String, scope: (String) -> JsonObject): String {
    if (!text.contains("_variable", true)) return text
    return variableRead.replace(text) { match ->
        val (action, type, quote, path) = match.destructured
        val value = scope(type.lowercase()).read(path).visible()
        val format = action.equals("format", true)
        val result = when {
            value is JsonPrimitive && value.isString -> value.content
            format -> value.yaml(quote.isNotEmpty())
            else -> value.toString()
        }
        if (!format || '\n' !in result) result else {
            val start = match.range.first
            val width = start - text.lastIndexOf('\n', start - 1) - 1
            result.replace("\n", "\n" + " ".repeat(width))
        }
    }
}
