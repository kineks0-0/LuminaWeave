package io.github.kineks0_0.luminaweave.ui.chat.components.request

import io.github.kineks0_0.luminaweave.domain.llm.RequestPart
import kotlinx.serialization.json.*

internal class RequestLine(
    val text: String, val parent: Int = -1, val depth: Int = 0,
    val summary: String? = null, val expanded: Boolean = true,
    val keyLength: Int = 0, val value: JsonPrimitive? = null, val event: Int? = null
) {
    val decoded = value?.takeIf { it.isString && (it.content.length > 80 || '\n' in it.content) }?.content
}

internal class RequestDocument(
    val raw: String?, val lines: List<RequestLine>, val format: String? = null
) {
    fun copyText(query: String, formatted: Boolean): String {
        if (query.isBlank()) return raw.orEmpty()
        val source = if (formatted && format == "格式化") lines.asSequence().map { it.text } else raw.orEmpty().lineSequence()
        return source.filter { it.contains(query, ignoreCase = true) }.joinToString("\n")
    }
}

internal fun requestDocument(raw: String?, part: RequestPart): RequestDocument {
    if (raw.isNullOrEmpty()) return RequestDocument(raw, emptyList())
    if (part != RequestPart.Reply) {
        val json = parseContainer(raw)
        if (json != null) return RequestDocument(raw, buildList { addJson(json) }, "格式化")
        if (part == RequestPart.Response && raw.lineSequence().any { it.startsWith("data:") || it.startsWith("event:") }) {
            return RequestDocument(raw, eventLines(raw), "按事件")
        }
    }
    return RequestDocument(raw, plainLines(raw))
}

internal fun plainLines(text: String) = buildList {
    for (line in text.lineSequence()) {
        var start = 0
        while (line.length - start > 2048) {
            var end = start + 2048
            if (line[end].isLowSurrogate()) end--
            add(RequestLine(line.substring(start, end)))
            start = end
        }
        add(RequestLine(line.substring(start)))
    }
}

private fun parseContainer(text: String): JsonElement? {
    if (text.firstOrNull { !it.isWhitespace() } !in listOf('{', '[')) return null
    return try { Json.parseToJsonElement(text) } catch (_: IllegalArgumentException) { null }
}

private fun MutableList<RequestLine>.addJson(
    element: JsonElement, parent: Int = -1, depth: Int = 0, key: String? = null, comma: String = ""
) {
    val prefix = if (key == null) "" else "${JsonPrimitive(key)}: "
    if (element is JsonPrimitive) {
        add(RequestLine("$prefix$element$comma", parent, depth, keyLength = prefix.length, value = element))
        return
    }
    val array = element is JsonArray
    val open = if (array) "[" else "{"
    val close = if (array) "]" else "}"
    val count = if (array) element.jsonArray.size else element.jsonObject.size
    if (count == 0) {
        add(RequestLine("$prefix$open$close$comma", parent, depth, keyLength = prefix.length))
        return
    }
    val role = ((element as? JsonObject)?.get("role") as? JsonPrimitive)?.contentOrNull
    val info = when {
        role != null -> {
            val content = (element.jsonObject["content"] as? JsonPrimitive)?.contentOrNull
            if (content == null) role else "$role · ${content.take(32).replace('\n', ' ')}"
        }
        array -> "$count 项"
        else -> "$count 个字段"
    }
    val index = size
    add(RequestLine("$prefix$open", parent, depth, " $info $close$comma", depth == 0 || array, prefix.length))
    var left = count
    fun child(name: String?, value: JsonElement) {
        addJson(value, index, depth + 1, name, if (--left > 0) "," else "")
    }
    if (array) element.jsonArray.forEach { child(null, it) }
    else element.jsonObject.forEach { (name, value) -> child(name, value) }
    add(RequestLine("$close$comma", index, depth))
}

// 以空行分隔 SSE 事件。多条 data 属于同一事件，末尾未结束的事件也保留。
private fun eventLines(text: String): List<RequestLine> = buildList {
    val block = mutableListOf<String>()
    var number = 0
    fun flush() {
        if (block.isEmpty()) return
        val data = block.filter { it.startsWith("data:") }.joinToString("\n") { it.removePrefix("data:").removePrefix(" ") }
        val json = parseContainer(data)
        val fields = json as? JsonObject
        val choice = (fields?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
        val delta = (choice?.get("delta") as? JsonObject)?.get("content") ?: fields?.get("delta")
        val snippet = (delta as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
            ?: (choice?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
            ?: (fields?.get("type") as? JsonPrimitive)?.contentOrNull ?: data
        val header = block.firstOrNull { it.startsWith("event:") } ?: if (data.isNotEmpty()) "data:" else block.first()
        val parent = size
        number++
        val summary = snippet.take(64).replace("\n", "\\n").replace("\r", "\\r")
        add(RequestLine(header, summary = summary, expanded = number == 1, event = number))
        if (json == null) block.forEach { add(RequestLine(it, parent)) }
        else {
            block.filterNot { it.startsWith("data:") }.forEach { add(RequestLine(it, parent)) }
            addJson(json, parent)
        }
        block.clear()
    }
    for (line in text.lineSequence()) if (line.isEmpty()) flush() else block.add(line)
    flush()
}
