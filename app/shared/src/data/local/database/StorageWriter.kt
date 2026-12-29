package io.github.kineks0_0.luminaweave.data.local.database

import androidx.compose.runtime.*
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.kineks0_0.luminaweave.data.local.backup.withDatabaseAccess
import io.github.kineks0_0.luminaweave.data.local.plugin.readBuiltInPlugins
import io.github.kineks0_0.luminaweave.StartupTimer
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// 异常消息可能包含聊天或模型配置，只展示根异常类型和调用位置。
internal fun Throwable.errorTrace(): String {
    val cause = generateSequence(this) { it.cause }.last()
    return (listOf(cause.javaClass.name) + cause.stackTrace.take(12)).joinToString("\n")
}

internal class StorageWriter(path: String, builder: RoomDatabase.Builder<ChatDatabase>) {
    private val writes = Channel<suspend ChatDatabase.() -> Unit>(Channel.UNLIMITED)
    val startup = StartupTimer()
    val display = CompletableDeferred<ChatStore.Display?>()
    val loaded = CompletableDeferred<ChatStore.Saved?>()
    var startupError: Exception? = null
        private set
    var failed by mutableStateOf(false)
        private set

    var errorTrace by mutableStateOf<String?>(null)
        private set

    fun dismissError() {
        if (!failed) errorTrace = null
    }

    // 草稿、发送和流式正文按操作顺序落盘，避免旧内容覆盖后续操作。
    private val writer = CoroutineScope(Dispatchers.IO).launch {
        try {
            File(path).withDatabaseAccess(shared = true) {
                val db = builder.setDriver(ChatDriver())
                    .addMigrations(*legacyMigrations())
                    .build()
                try {
                    val prefs = db.settings().preferences().associate { it.name to it.enabled }
                    display.complete(ChatStore.Display(prefs))
                    startup.mark("room-preferences")
                    val builtIns = readBuiltInPlugins()
                    startup.mark("built-in-plugins")
                    val saved = db.transaction { restore(builtIns, prefs, startup) }
                    // 后台预读密钥，书架和后续写入无需等待 Android Keystore。
                    val services = saved.library.services.values.toList()
                    launch { services.forEach { it.key } }
                    startup.mark("storage-ready")
                    loaded.complete(saved)
                    for (write in writes) db.write()
                } finally {
                    db.close()
                }
            }
        } catch (e: Exception) {
            if (!loaded.isCompleted) startupError = e else errorTrace = e.errorTrace()
            failed = true
            display.complete(null)
            loaded.complete(null)
            writes.cancel()
            e.printStackTrace()
        }
    }

    suspend fun awaitClosed() = writer.join()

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
                errorTrace = e.errorTrace()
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

    fun enqueueTransaction(block: suspend ChatDatabase.() -> Unit): CompletableDeferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        enqueue(onFailure = { result.complete(false) }) {
            transaction(block)
            result.complete(true)
        }
        return result
    }

    // 需要确认写入结果的操作在事务成功后再更新界面或发布事件。
    suspend fun commit(block: suspend ChatDatabase.() -> Unit): Boolean {
        return awaitResult { transaction(block) } != null
    }
}
