package io.github.kineks0_0.luminaweave.data.local.library

import androidx.room.Entity
import io.github.kineks0_0.luminaweave.data.local.exchange.entryRows
import io.github.kineks0_0.luminaweave.data.local.exchange.entryRules
import io.github.kineks0_0.luminaweave.data.local.exchange.json
import io.github.kineks0_0.luminaweave.domain.library.LibraryDrafts
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import kotlinx.serialization.json.*

@Entity(tableName = "editor_draft", primaryKeys = ["owner", "position"])
internal class EditorDraftRow(val owner: String, val position: Int, val value: String)

// 名称用 -1，条目沿用书内位置，尚未生效的新条目排在末尾。
internal suspend fun LibraryDao.replaceDrafts(owner: String, drafts: LibraryDrafts) {
    deleteDrafts(owner)
    drafts.name?.let { insertDraft(EditorDraftRow(owner, -1, it)) }
    for ((position, draft) in drafts.entries) {
        insertDraft(EditorDraftRow(owner, position, draft.encode()))
    }
}

// 旧备份没有草稿分区，原条目位置已不可靠。将本地草稿移到新书末尾，待用户单独确认内容。
internal suspend fun LibraryDao.detachBookDrafts(books: Set<String>) {
    val pending = drafts().filter { it.owner in books }.groupBy { it.owner }
    if (pending.isEmpty()) return
    val counts = worldBooks().associate { it.id to it.entryCount }
    for ((id, rows) in pending) {
        var position = counts[id] ?: bookOriginal(id)?.let { Json.parseToJsonElement(it).jsonObject.entryRows()?.size } ?: 0
        deleteDrafts(id)
        for (row in rows.sortedBy { it.position }) {
            insertDraft(if (row.position < 0) row else EditorDraftRow(id, position++, row.value))
        }
    }
}

internal fun EntryDraft.encode() = buildJsonObject {
    put("title", entry.title)
    put("text", entry.text)
    put("constant", entry.constant)
    put("enabled", entry.enabled)
    put("caseSensitive", entry.caseSensitive)
    entry.unsupported?.let { put("unsupported", it) }
    entry.originalRule?.let { put("originalRule", it) }
    put("keys", JsonArray(entry.keys.map(::JsonPrimitive)))
    put("secondary", JsonArray(entry.secondaryKeys.map(::JsonPrimitive)))
    put("condition", entry.condition.name)
    put("position", entry.position.name)
    put("rules", entry.rules.json())
    put("pending", keyword)
    put("pendingSecondary", secondary)
    put("depth", depth)
    put("order", order)
    putJsonObject("invalidNumbers") {
        for ((issue, input) in invalidNumbers) put(issue.name, input)
    }
}.toString()

internal fun decodeEntryDraft(json: String): EntryDraft {
    val data = Json.parseToJsonElement(json).jsonObject
    fun field(key: String) = data.getValue(key).jsonPrimitive.content
    fun words(key: String) = data.getValue(key).jsonArray.map { it.jsonPrimitive.content }
    return EntryDraft(WorldEntry(
        title = field("title"), text = field("text"), keys = words("keys"),
        constant = field("constant").toBoolean(), enabled = field("enabled").toBoolean(),
        caseSensitive = field("caseSensitive").toBoolean(),
        unsupported = data["unsupported"]?.jsonPrimitive?.content,
        originalRule = data["originalRule"]?.jsonPrimitive?.content,
        secondaryKeys = words("secondary"), condition = KeyCondition.valueOf(field("condition")),
        position = BookPosition.valueOf(field("position")), rules = data.getValue("rules").jsonObject.entryRules()
    ), field("pending"), field("pendingSecondary"), field("depth"), field("order"),
        data.getValue("invalidNumbers").jsonObject.entries.associate { EntryIssue.valueOf(it.key) to it.value.jsonPrimitive.content })
}
