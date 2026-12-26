package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.sdk.*
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class MemoryEntry(
    val fact: Fact, val recordedAt: Int, val source: MemorySource?, val manual: Boolean,
    val dependencies: List<MemorySource> = emptyList()
) {
    val origin get() = source?.let { "来源 · ${it.label}" } ?: "记录于第 $recordedAt 条"
}

internal data class MemoryPosition(
    val path: List<ChatMessage>, val references: Int, val entries: List<MemoryEntry>, val summaries: List<MemorySummary>,
    val schemas: Map<String, MemorySchema>
) {
    fun eventsAt(place: String) = entries.filter { it.fact.table == "event" && it.fact.fields["place"] == place }
        .sortedBy { it.source?.range?.first ?: it.recordedAt - 1 }

    fun directory(path: String) = entries.filter {
        it.fact.path == path || path.isNotBlank() && it.fact.path.startsWith("$path/")
    }

    fun table(id: String, where: Map<String, String> = emptyMap()): MemoryTable? {
        val schema = schemas[id] ?: return null
        val rows = entries.filter { row ->
            row.fact.table == id && where.all { (key, value) -> row.fact.fields[key] == value }
        }.map { row ->
            MemoryRecord(row.fact, row.recordedAt, row.source?.range?.let { it.first + 1..it.last + 1 })
        }
        return MemoryTable(id, schema.label, schema.columns, rows)
    }
}

internal class MemoryLog(
    private val chat: Int, private val writer: StorageWriter?, rows: List<MemoryRow> = emptyList()
) {
    private val lock = Mutex()
    private val batches = mutableMapOf<Pair<Int, String>, Mutex>()
    fun batchLock(branch: Int, plugin: String) = batches.getOrPut(branch to plugin) { Mutex() }
    private val operations = rows.toMutableStateList()
    private val byNode by derivedStateOf { operations.groupBy { it.message } }
    private class Snapshot(val rows: List<MemoryRow>, val entries: List<MemoryEntry>, val schemas: Map<String, MemorySchema>) {
        val facts = entries.map { it.fact }

        fun read(mapped: Boolean): List<MemoryEntry> {
            if (!mapped) return entries
            val items = schemas.getValue("item")
            return entries.map { entry ->
                val fact = entry.fact
                if (fact.table != items.id) return@map entry
                val fields = fact.fields - inventoryFields
                entry.copy(fact = fact.copy(fields = fields, content = items.describe(fields)))
            }
        }
    }
    private var snapshot: Snapshot? = null

    fun at(path: List<ChatMessage>): List<Fact> = replay(path)?.facts.orEmpty()

    fun position(conversation: Conversation, branch: Branch = conversation.active, at: Int = if (branch == conversation.active) conversation.messages.size else branch.messages.size): MemoryPosition {
        require(conversation.id == chat && branch in conversation.branches && at in 0..branch.messages.size)
        val path = branch.messages.take(at)
        val references = path.lastOrNull()?.let { conversation.tree.node(it.id).references } ?: 0
        val state = replay(path)
        return MemoryPosition(path, references, state?.read(conversation.role.inventoryPath.isNotEmpty()).orEmpty(),
            branch.summaries.filter { it.at <= at },
            state?.schemas ?: memorySchemas)
    }

    fun available(context: MessageContext) = availableEntries(context).map { it.fact }

    fun availableEntries(context: MessageContext, path: List<ChatMessage> = context.path): List<MemoryEntry> {
        val state = replay(path) ?: return emptyList()
        return state.read(!context.input.role?.inventoryPath.isNullOrEmpty()).filter { entry ->
            val allowed = when {
                entry.source != null -> context.allows(entry.source)
                entry.manual -> !context.path[entry.recordedAt - 1].hiddenFromPrompt
                else -> context.allows(MemorySource(0 until entry.recordedAt))
            }
            allowed && entry.dependencies.all(context::allows)
        }
    }

    private fun replay(path: List<ChatMessage>): Snapshot? {
        if (operations.isEmpty()) return null
        val index = byNode
        val rows = buildList<MemoryRow> {
            for (message in path) {
                index[message.id]?.filterTo(this) { it.revision == message.contentRevision }
            }
        }
        if (rows.isEmpty()) return null
        // 迟到的操作可能插入共同祖先，只复用顺序完全相同的前缀。
        val prior = snapshot?.takeIf { it.rows.size <= rows.size && rows.subList(0, it.rows.size) == it.rows }
        val start = prior?.rows?.size ?: 0
        if (prior != null && start == rows.size) return prior
        val schemas = (prior?.schemas ?: memorySchemas).toMutableMap()
        val facts = prior?.entries.orEmpty().associateByTo(linkedMapOf()) { it.fact.id }
        val positions = path.indices.associateBy { path[it].id }
        for (i in start until rows.size) {
            val row = rows[i]
            if (row.content == null) facts.remove(row.fact)
            else if (row.fact == "M${row.sequence}" || row.fact in facts) {
                val data = row.details?.let { Json.parseToJsonElement(it).jsonObject }
                val previous = facts[row.fact]
                val change = readChange(row.fact, row.content, data)
                val fact = change.applyTo(previous?.fact, row.fact, row.message, row.time, schemas)
                val dependencies = if (previous != null && (fact.table != null || change.content == null))
                    previous.dependencies + listOfNotNull(previous.source) else emptyList()
                facts[row.fact] = MemoryEntry(fact, positions.getValue(row.message) + 1, MemorySource.read(data),
                    data?.get("manual") == JsonPrimitive(true), dependencies)
            }
        }
        return Snapshot(rows, facts.values.toList(), schemas).also { snapshot = it }
    }

    suspend fun append(
        path: List<ChatMessage>, changes: List<Change>, progress: NativeRow? = null,
        evidence: MemorySource? = null, expected: List<Fact>? = null, mapped: Boolean = false
    ): Boolean = lock.withLock {
        val source = path.lastOrNull() ?: return@withLock false
        if (changes.isEmpty() && progress == null) return@withLock true
        val time = Clock.System.now().toEpochMilliseconds()
        var index = operations.lastOrNull()?.sequence ?: 0
        val prior = if (changes.isEmpty()) null else replay(path)
        val current = prior?.read(mapped).orEmpty().associateTo(mutableMapOf()) { it.fact.id to it.fact }
        // 在整批操作开始前排除提取期间被修改或遗忘的条目，同一批内可以继续更新和引用。
        if (expected != null) current.values.retainAll(expected.toSet())
        val schemas = (prior?.schemas ?: memorySchemas).toMutableMap()
        val addedPlaces = mutableListOf<Fact>()
        val rows = changes.mapNotNull { change ->
            val previous = current[change.id]
            if (change.id != null && previous == null) return@mapNotNull null
            val id = change.id ?: "M${index + 1}"
            val schema = schemas[previous?.table ?: change.table]
            var resolved = if (schema == null || change.forget) change else schema.resolve(change, index + 1)
            if (mapped && resolved.table == "item") resolved = resolved.copy(fields = resolved.fields - inventoryFields)
            val place = resolved.fields["place"]
            if (resolved.table == "event" && place != null) {
                val known = current[place]?.takeIf { it.table == "place" }
                val target = known ?: addedPlaces.singleOrNull { it.fields["name"] == place }
                val fields = if (target == null) resolved.fields - "place" else resolved.fields + ("place" to target.id)
                resolved = resolved.copy(fields = fields)
            }
            val content = if (change.forget) {
                current.remove(id)
                null
            } else {
                if (change.table != null && schema == null) return@mapNotNull null
                val fact = resolved.applyTo(previous, id, source.id, time, schemas)
                if (fact.content.isBlank() || previous?.copy(message = source.id, time = time) == fact) return@mapNotNull null
                current[id] = fact
                if (previous == null && fact.table == "place") addedPlaces.add(fact)
                resolved.content.orEmpty()
            }
            val details = buildJsonObject {
                if (evidence == null) put("manual", true) else put("source", evidence.json())
                resolved.writeDetails(this)
            }.toString()
            MemoryRow(chat, ++index, source.id, source.contentRevision, id, content, time, details)
        }
        if (rows.isEmpty() && progress == null) return@withLock true
        // 写入入队后不会随面板关闭而取消，持锁等到序号和数据库一致。
        withContext(NonCancellable) {
            val saved = writer?.commit {
                if (rows.isNotEmpty()) nativeData().append(rows)
                if (progress != null) nativeData().put(progress)
            } != false
            if (saved) operations.addAll(rows)
            saved
        }
    }
}
