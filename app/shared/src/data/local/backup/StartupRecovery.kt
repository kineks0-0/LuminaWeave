package io.github.kineks0_0.luminaweave.data.local.backup

import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid
import kotlinx.coroutines.*

private val suffixes = listOf("", "-wal", "-shm", "-journal")

// JVM 不允许同一进程重复锁定同一区间，即使双方都申请共享锁。
private val accesses = mutableMapOf<File, DatabaseAccess>()

private class DatabaseAccess(val file: RandomAccessFile, val shared: Boolean) {
    var users = 1
}

private fun File.acquireAccess(shared: Boolean): Closeable {
    val database = canonicalFile
    val access = synchronized(accesses) {
        val current = accesses[database]
        if (current != null) {
            check(shared && current.shared)
            current.users++
            current
        } else {
            val pending = File("$database.restoring")
            val read = shared && !pending.exists()
            val file = RandomAccessFile("$database.access", "rw")
            try {
                checkNotNull(file.channel.tryLock(0, Long.MAX_VALUE, read))
                if (pending.exists()) {
                    check(!read)
                    database.finishRestore(pending)
                }
                DatabaseAccess(file, shared).also { accesses[database] = it }
            } catch (e: Throwable) {
                file.close()
                throw e
            }
        }
    }
    return Closeable {
        synchronized(accesses) {
            if (--access.users == 0) {
                accesses.remove(database)
                access.file.close()
            }
        }
    }
}

// 正常使用时可共享，快照、恢复和清空必须等所有实例关闭数据库。
internal inline fun <T> File.withDatabaseAccess(shared: Boolean = false, block: () -> T): T =
    acquireAccess(shared).use { block() }

// 新库移出临时目录是提交点。中断后在 Room 打开前还原旧文件，或归档已换下的原库。
internal fun File.finishRestore(pending: File) {
    val replacement = pending.resolve("replacement")
    if (replacement.exists()) {
        for (suffix in suffixes) {
            val saved = pending.resolve(name + suffix)
            if (saved.exists()) Files.move(saved.toPath(), File(path + suffix).toPath(), ATOMIC_MOVE)
        }
        Files.delete(replacement.toPath())
        Files.delete(pending.toPath())
    } else {
        Files.move(pending.toPath(), resolveSibling("before-restore-${Uuid.random()}").toPath(), ATOMIC_MOVE)
    }
}

/** 不通过 Room 打开故障库，保留尚未合并到主文件的事务。 */
internal fun File.exportSnapshot(output: OutputStream) {
    ZipOutputStream(output.buffered()).use { zip ->
        withDatabaseAccess {
            check(isFile)
            for (suffix in suffixes) {
                val file = File(path + suffix)
                if (!file.isFile) continue
                zip.putNextEntry(ZipEntry(name + suffix))
                file.inputStream().use { it.copyTo(zip) }
            }
        }
    }
}

internal suspend fun File.restoreBackup(backup: DataBackup, createStore: (String) -> ChatStore): Unit = withContext(Dispatchers.IO) {
    val folder = checkNotNull(absoluteFile.parentFile).toPath()
    val stage = Files.createTempDirectory(folder, "restore-").toFile()
    try {
        // ZipInputStream 允许缺少尾部目录的截断文件。固定本次导入内容并检查 ZIP 目录。
        val archive = stage.resolve("backup.zip")
        backup.open().use { input -> archive.outputStream().use { input.copyTo(it) } }
        ZipFile(archive).close()
        val source = DataBackup(archive::inputStream)
        require(source.options == backup.options)
        val candidate = stage.resolve(name)
        val store = createStore(candidate.path)
        try {
            checkNotNull(store.loaded.await())
            val (_, saved) = checkNotNull(source.restore(store, source.options))
            check(saved.chats.size == source.options[BackupGroup.Chats].orEmpty().size)
        } finally {
            withContext(NonCancellable) { store.close().join() }
        }
        check(!store.failed && File(candidate.path + "-wal").length() == 0L)
        ensureActive()
        withDatabaseAccess {
            val pending = Files.createDirectory(File("$path.restoring").toPath()).toFile()
            val replacement = pending.resolve("replacement")
            Files.move(candidate.toPath(), replacement.toPath(), ATOMIC_MOVE)
            try {
                for (suffix in suffixes) {
                    val file = File(path + suffix)
                    if (file.exists()) Files.move(file.toPath(), pending.resolve(file.name).toPath(), ATOMIC_MOVE)
                }
                Files.move(replacement.toPath(), toPath(), ATOMIC_MOVE)
            } finally {
                finishRestore(pending)
            }
        }
    } finally {
        stage.deleteRecursively()
    }
}
