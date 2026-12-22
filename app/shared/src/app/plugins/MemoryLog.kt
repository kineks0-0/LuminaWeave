package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.sdk.*
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class MemoryLog(
    private val chat: Int, private val writer: StorageWriter?, rows: List<MemoryRow> = emptyList()
) {
    private val lock = Mutex()
    private val batches = mutableMapOf<Pair<Int, String>, Mutex>()
    fun batchLock(branch: Int, plugin: String) = batches.getOrPut(branch to plugin) { Mutex() }
    private val operations = rows.toMutableStateList()
    private val byNode by derivedStateOf { operations.groupBy { it.message } }
    private class Snapshot(val rows: List<MemoryRow>, val facts: List<Fact>)
    private var snapshot: Snapshot? = null

    fun at(path: List<ChatMessage>): List<Fact> {
        if (operations.isEmpty()) return emptyList()
        val index = byNode
        val rows = buildList<MemoryRow> {
            for (message in path) {
                index[message.id]?.filterTo(this) { it.revision == message.contentRevision }
            }
        }
        if (rows.isEmpty()) return emptyList()
        // 迟到的操作可能插入共同祖先，只复用顺序完全相同的前缀。
        val prior = snapshot?.takeIf { it.rows.size <= rows.size && rows.subList(0, it.rows.size) == it.rows }
        val start = prior?.rows?.size ?: 0
        if (prior != null && start == rows.size) return prior.facts
        val facts = prior?.facts.orEmpty().associateByTo(linkedMapOf()) { it.id }
        for (i in start until rows.size) {
            val row = rows[i]
            if (row.content == null) facts.remove(row.fact)
            else if (row.fact == "M${row.sequence}" || row.fact in facts) {
                facts[row.fact] = Fact(row.fact, row.content, row.message, row.time)
            }
        }
        return facts.values.toList().also { snapshot = Snapshot(rows, it) }
    }

    suspend fun append(path: List<ChatMessage>, changes: List<Change>, progress: NativeRow? = null): Boolean = lock.withLock {
        val source = path.lastOrNull() ?: return@withLock false
        if (changes.isEmpty() && progress == null) return@withLock true
        val time = Clock.System.now().toEpochMilliseconds()
        var index = operations.lastOrNull()?.sequence ?: 0
        val rows = changes.map { change ->
            index++
            MemoryRow(chat, index, source.id, source.contentRevision, change.id ?: "M$index", change.content, time)
        }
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
