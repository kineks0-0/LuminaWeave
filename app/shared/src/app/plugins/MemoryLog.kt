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
    val fact: Fact, val recordedAt: Int, val source: MemorySource?, val manual: Boolean
) {
    val origin get() = source?.let { "来源 · ${it.label}" } ?: "记录于第 $recordedAt 条"
}

internal data class MemoryPosition(
    val path: List<ChatMessage>, val references: Int, val entries: List<MemoryEntry>, val summaries: List<MemorySummary>
)

internal class MemoryLog(
    private val chat: Int, private val writer: StorageWriter?, rows: List<MemoryRow> = emptyList()
) {
    private val lock = Mutex()
    private val batches = mutableMapOf<Pair<Int, String>, Mutex>()
    fun batchLock(branch: Int, plugin: String) = batches.getOrPut(branch to plugin) { Mutex() }
    private val operations = rows.toMutableStateList()
    private val byNode by derivedStateOf { operations.groupBy { it.message } }
    private class Snapshot(val rows: List<MemoryRow>, val entries: List<MemoryEntry>) {
        val facts = entries.map { it.fact }
    }
    private var snapshot: Snapshot? = null

    fun at(path: List<ChatMessage>): List<Fact> = replay(path)?.facts.orEmpty()

    fun position(conversation: Conversation, branch: Branch = conversation.active, at: Int = conversation.messages.size): MemoryPosition {
        require(conversation.id == chat && branch in conversation.branches && at in 0..branch.messages.size)
        val path = branch.messages.take(at)
        val references = path.lastOrNull()?.let { conversation.tree.node(it.id).references } ?: 0
        return MemoryPosition(path, references, replay(path)?.entries.orEmpty(), branch.summaries.filter { it.at <= at })
    }

    fun available(context: MessageContext): List<Fact> {
        val state = replay(context.path) ?: return emptyList()
        return state.entries.mapNotNull { entry ->
            val allowed = when {
                entry.source != null -> context.allows(entry.source)
                entry.manual -> !context.path[entry.recordedAt - 1].hiddenFromPrompt
                else -> context.allows(MemorySource(0 until entry.recordedAt))
            }
            entry.fact.takeIf { allowed }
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
        val facts = prior?.entries.orEmpty().associateByTo(linkedMapOf()) { it.fact.id }
        val positions = path.indices.associateBy { path[it].id }
        for (i in start until rows.size) {
            val row = rows[i]
            if (row.content == null) facts.remove(row.fact)
            else if (row.fact == "M${row.sequence}" || row.fact in facts) {
                val data = row.details?.let { Json.parseToJsonElement(it).jsonObject }
                val fact = Fact(row.fact, row.content, row.message, row.time)
                facts[row.fact] = MemoryEntry(fact, positions.getValue(row.message) + 1, MemorySource.read(data),
                    data?.get("manual") == JsonPrimitive(true))
            }
        }
        return Snapshot(rows, facts.values.toList()).also { snapshot = it }
    }

    suspend fun append(
        path: List<ChatMessage>, changes: List<Change>, progress: NativeRow? = null,
        evidence: MemorySource? = null, expected: List<Fact>? = null
    ): Boolean = lock.withLock {
        val source = path.lastOrNull() ?: return@withLock false
        if (changes.isEmpty() && progress == null) return@withLock true
        val time = Clock.System.now().toEpochMilliseconds()
        var index = operations.lastOrNull()?.sequence ?: 0
        val current by lazy { at(path).associateBy { it.id } }
        val details = buildJsonObject {
            if (evidence == null) put("manual", true) else put("source", evidence.json())
        }.toString()
        val rows = changes.mapNotNull { change ->
            // 提取期间手动修改或遗忘的条目留待新剧情更新。
            if (change.id != null && expected != null && current[change.id] !in expected) return@mapNotNull null
            index++
            MemoryRow(chat, index, source.id, source.contentRevision, change.id ?: "M$index", change.content, time, details)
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
