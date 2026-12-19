package io.github.kineks0_0.luminaweave.data.local

import androidx.compose.runtime.*
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal class StorageWriter(builder: RoomDatabase.Builder<ChatDatabase>) {
    private val writes = Channel<suspend ChatDatabase.() -> Unit>(Channel.UNLIMITED)
    val loaded = CompletableDeferred<ChatStore.Saved?>()
    var failed by mutableStateOf(false)
        private set

    var operationFailed by mutableStateOf(false)
        private set

    fun dismissError() {
        operationFailed = false
    }

    // 草稿、发送和流式正文按操作顺序落盘，避免旧内容覆盖后续操作。
    private val writer = CoroutineScope(Dispatchers.IO).launch {
        try {
            val builtIns = readBuiltInPlugins()
            val db = builder.setDriver(ChatDriver())
                .addMigrations(*legacyMigrations())
                .build()
            try {
                loaded.complete(db.transaction { restore(builtIns) })
                for (write in writes) db.write()
            } finally {
                db.close()
            }
        } catch (e: Exception) {
            failed = true
            loaded.complete(null)
            writes.cancel()
            e.printStackTrace()
        }
    }

    fun close(): Job {
        writes.close()
        return writer
    }

    private suspend fun <T> ChatDatabase.transaction(block: suspend ChatDatabase.() -> T): T =
        useWriterConnection { connection -> connection.immediateTransaction { this@transaction.block() } }

    // 单次操作失败只回滚本次事务，后续任务继续按顺序执行。
    fun enqueue(
        onFailure: () -> Unit = {},
        block: suspend ChatDatabase.() -> Unit
    ) {
        val queued = writes.trySend {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                operationFailed = true
                onFailure()
                e.printStackTrace()
            }
        }
        if (queued.isFailure) onFailure()
    }

    suspend fun <T> awaitResult(block: suspend ChatDatabase.() -> T): T? {
        val result = CompletableDeferred<T?>()
        enqueue(onFailure = { result.complete(null) }) { result.complete(block()) }
        return kotlinx.coroutines.selects.select {
            result.onAwait { it }
            writer.onJoin { null }
        }
    }

    fun writeTransaction(block: suspend ChatDatabase.() -> Unit) {
        enqueue { transaction(block) }
    }

    // 需要确认写入结果的操作在事务成功后再更新界面或发布事件。
    suspend fun commit(block: suspend ChatDatabase.() -> Unit): Boolean {
        return awaitResult { transaction(block) } != null
    }
}
