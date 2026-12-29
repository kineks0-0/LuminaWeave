package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import kotlinx.serialization.json.*

/** 范围按分支内的消息下标保存。只记录提示词规则实际改动的正文，未改动的部分仍从原消息读取。 */
internal data class MemorySource(
    val range: IntRange, val filtered: Map<Int, String> = emptyMap(), val revisions: Map<Int, Int> = emptyMap(),
    val manual: Boolean = false
) {
    val label get() = if (range.first == range.last) "第 ${range.first + 1} 条" else "第 ${range.first + 1}–${range.last + 1} 条"

    fun afterDeletion(index: Int): MemorySource? = when {
        index in range -> null
        index > range.last -> this
        else -> copy(range = range.first - 1..range.last - 1,
            filtered = filtered.mapKeys { it.key - 1 }, revisions = revisions.mapKeys { it.key - 1 })
    }

    fun json() = buildJsonObject {
        put("start", range.first)
        put("end", range.last)
        if (manual) put("manual", true)
        if (revisions.isNotEmpty()) putJsonObject("revisions") { for ((i, version) in revisions) put(i.toString(), version) }
        if (filtered.isNotEmpty()) putJsonObject("filtered") { for ((i, text) in filtered) put(i.toString(), text) }
    }

    companion object {
        fun read(data: JsonObject?, key: String = "source") = data?.get(key)?.jsonObject?.let(::fromJson)

        fun fromJson(obj: JsonObject): MemorySource {
            val range = obj.getValue("start").jsonPrimitive.int..obj.getValue("end").jsonPrimitive.int
            return MemorySource(range, obj["filtered"]?.jsonObject.orEmpty().entries.associate {
                it.key.toInt() to it.value.jsonPrimitive.content
            }, obj["revisions"]?.jsonObject.orEmpty().entries.associate { it.key.toInt() to it.value.jsonPrimitive.int },
                manual = obj["manual"] == JsonPrimitive(true))
        }
    }
}

internal val MessageContext.filtersMessages get() = input.scripts.any {
    it.applies(Target.Reply, null, false) || it.applies(Target.User, null, false)
}

internal fun MessageContext.source(range: IntRange): MemorySource {
    val regex = filtersMessages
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

internal fun MessageContext.allows(saved: MemorySource): Boolean {
    if (saved.range.last >= path.size) return false
    // 手写正文只依附于记录位置，不来自该消息被正则处理后的文本。
    if (saved.manual) return !path[saved.range.last].hiddenFromPrompt
    return source(saved.range).filtered == saved.filtered
}
