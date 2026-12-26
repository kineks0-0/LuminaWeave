package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.plugin.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import kotlinx.serialization.json.*

/** 范围按分支内的消息下标保存。只记录提示词规则实际改动的正文，未改动的部分仍从原消息读取。 */
internal data class MemorySource(
    val range: IntRange, val filtered: Map<Int, String> = emptyMap(), val revisions: Map<Int, Int> = emptyMap()
) {
    val label get() = if (range.first == range.last) "第 ${range.first + 1} 条" else "第 ${range.first + 1}–${range.last + 1} 条"

    fun json() = buildJsonObject {
        put("start", range.first)
        put("end", range.last)
        if (revisions.isNotEmpty()) putJsonObject("revisions") { for ((i, version) in revisions) put(i.toString(), version) }
        if (filtered.isNotEmpty()) putJsonObject("filtered") { for ((i, text) in filtered) put(i.toString(), text) }
    }

    companion object {
        fun read(data: JsonObject?, key: String = "source"): MemorySource? {
            val obj = data?.get(key)?.jsonObject ?: return null
            val range = obj.getValue("start").jsonPrimitive.int..obj.getValue("end").jsonPrimitive.int
            return MemorySource(range, obj["filtered"]?.jsonObject.orEmpty().entries.associate {
                it.key.toInt() to it.value.jsonPrimitive.content
            }, obj["revisions"]?.jsonObject.orEmpty().entries.associate { it.key.toInt() to it.value.jsonPrimitive.int })
        }
    }
}

internal fun MessageContext.source(range: IntRange): MemorySource {
    val regex = input.scripts.any { it.applies(Target.Reply, null, false) || it.applies(Target.User, null, false) }
    val revisions = range.filter { path[it].contentRevision != 0 }.associateWith { path[it].contentRevision }
    if (!regex && visible.size == path.size) return MemorySource(range, revisions = revisions)
    return MemorySource(range, buildMap {
        for (i in range) {
            val message = path[i]
            if (message.hiddenFromPrompt) put(i, "")
            else if (regex && prompt(i) != (input.story?.prompt(message) ?: message.text)) put(i, prompt(i))
        }
    }, revisions)
}

internal fun MessageContext.allows(saved: MemorySource): Boolean =
    saved.range.last < path.size && source(saved.range).filtered == saved.filtered
