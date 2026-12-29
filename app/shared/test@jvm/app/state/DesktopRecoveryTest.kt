package io.github.kineks0_0.luminaweave.app.state

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.StartupState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withEmptyDatabase
import io.github.kineks0_0.luminaweave.clearDatabase
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import java.io.File
import kotlin.test.*

class DesktopRecoveryTest {
    @Test
    fun clearIncompatibleDatabaseAndReopen() = withEmptyDatabase { path ->
        BundledSQLiteDriver().open(path).use { it.execSQL("PRAGMA user_version = 999") }
        val store = ChatStore(path)
        assertNull(store.loaded.await())
        store.close().join()
        val other = File(path).resolveSibling("backup.db").apply { createNewFile() }
        val files = listOf("", "-wal", "-shm", "-journal").map { File(path + it) }
        files.forEach { it.createNewFile() }
        clearDatabase(path)
        assertTrue(files.none { it.exists() })
        assertTrue(other.exists())
        reopen(path) { assertEquals(StartupState.Ready, it.startup) }
    }
}
