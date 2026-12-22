package io.github.kineks0_0.luminaweave.domain.chat

import kotlinx.serialization.json.*

/** 仅暂存可能跨分片的标签前缀。正文交给原流式路径，数据在正常结束后才可读。 */
internal class ReplyEnvelope(private val emit: (String) -> Unit) {
    private var prefix = ""
    private var start = true
    private var wrapped = false
    private var data: StringBuilder? = null

    fun append(chunk: String) {
        data?.let { it.append(chunk); return }
        var text = prefix + chunk
        prefix = ""
        if (start) {
            val stripped = text.trimStart()
            if ("<lw-reply>".startsWith(stripped) && stripped != "<lw-reply>") {
                prefix = text
                return
            }
            wrapped = stripped.startsWith("<lw-reply>")
            if (wrapped) text = stripped.removePrefix("<lw-reply>")
            start = false
        }
        val end = if (wrapped) text.indexOf("</lw-reply>") else header.find(text)?.range?.first ?: -1
        if (end >= 0) {
            if (end > 0) emit(text.take(end))
            data = StringBuilder(text.substring(end))
            return
        }
        val index = text.lastIndexOf('<')
        if (index >= 0) {
            val suffix = text.substring(index)
            val pending = if (wrapped) "</lw-reply>".startsWith(suffix)
                else "<lw-plugin".startsWith(suffix) || (suffix.startsWith("<lw-plugin") &&
                    suffix.getOrNull("<lw-plugin".length)?.isWhitespace() == true && '>' !in suffix)
            if (pending) prefix = suffix
        }
        if (text.length > prefix.length) emit(text.dropLast(prefix.length))
    }

    fun finish(): Map<String, JsonObject> {
        if (prefix.isNotEmpty()) emit(prefix)
        return parseBlocks(data?.toString().orEmpty())
    }
}

private val header = Regex("""<lw-plugin\s+id="([^"<>]+)"\s*>""")
internal fun parseBlocks(text: String): Map<String, JsonObject> = buildMap {
    val blocks = header.findAll(text).toList()
    blocks.forEachIndexed { i, match ->
        val segment = text.substring(match.range.last + 1, blocks.getOrNull(i + 1)?.range?.first ?: text.length)
        val end = segment.lastIndexOf("</lw-plugin>")
        if (end >= 0) {
            val value = runCatching { Json.parseToJsonElement(segment.take(end)) as? JsonObject }.getOrNull()
            if (value != null) put(match.groupValues[1], value)
        }
    }
}
