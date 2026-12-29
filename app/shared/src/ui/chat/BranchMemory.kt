package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryPosition
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation

internal class BranchMemory(chat: Conversation, log: MemoryLog, origin: Branch, at: Int, target: Branch) {
    data class Record(val label: String, val text: String)
    class Row(val current: Record?, val other: Record?) {
        val shared = current?.takeIf { it == other }
        val label = when {
            current == null -> other?.label
            other == null || current.label == other.label -> current.label
            else -> null
        }
    }

    val summaries: List<Row>
    val facts: List<Row>

    init {
        val current = log.position(chat, origin, at)
        val other = log.position(chat, target, target.messages.size)

        // 版本号只在分支内有意义。按覆盖范围对齐聊天实际采用的摘要。
        fun MemoryPosition.selected(branch: Branch) = if (summaries.isEmpty()) emptyMap() else
            chat.memory.history(branch, path).selected.associate { it.range to Record(it.label, it.text) }

        summaries = compare(current.selected(origin), other.selected(target))
        facts = compare(current.records(), other.records())
    }

    private fun <K> compare(current: Map<K, Record>, other: Map<K, Record>) =
        (current.keys + other.keys).map { Row(current[it], other[it]) }

    private fun MemoryPosition.records(): Map<String, Record> {
        val byId = entries.associate { it.fact.id to it.fact }
        return byId.mapValues { (_, fact) ->
            val schema = schemas[fact.table]
            val place = fact.fields["place"]?.let { byId[it]?.fields?.get("name") }
            val text = if (place != null && schema != null) schema.describe(fact.fields + ("place" to place)) else fact.content
            Record(fact.path.ifBlank { schema?.label.orEmpty() }, text)
        }
    }
}
