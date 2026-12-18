package io.github.kineks0_0.luminaweave.domain.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 正文正常流式落盘。即使标签被拆在相邻两段里，扩展也不会进入历史或摘要。 */
internal class StructuredReply(private val emit: (String) -> Unit) {
    private val marker = "<lw-data>"
    private var pending = ""
    private var data: StringBuilder? = null

    fun append(chunk: String) {
        data?.let { it.append(chunk); return }
        val text = pending + chunk
        val start = text.indexOf(marker)
        if (start >= 0) {
            if (start > 0) emit(text.take(start))
            data = StringBuilder(text.substring(start + marker.length))
            pending = ""
            return
        }
        val split = text.lastIndexOf('<')
        pending = if (split >= 0 && marker.startsWith(text.substring(split))) text.substring(split) else ""
        if (text.length > pending.length) emit(text.dropLast(pending.length))
    }

    fun finish(): String? {
        if (pending.isNotEmpty()) emit(pending)
        val raw = data?.toString()?.trim() ?: return null
        if (!raw.endsWith("</lw-data>")) return null
        return runCatching { Json.parseToJsonElement(raw.removeSuffix("</lw-data>")) as? JsonObject }
            .getOrNull()?.toString()
    }
}
