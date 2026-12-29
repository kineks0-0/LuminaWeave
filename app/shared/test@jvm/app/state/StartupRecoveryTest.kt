package io.github.kineks0_0.luminaweave.app.state

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.clearDatabase
import io.github.kineks0_0.luminaweave.data.local.backup.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.ui.ErrorDetailsButton
import io.github.kineks0_0.luminaweave.ui.StartupRecoveryScreen
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.test.*

class StartupRecoveryTest {
    @Test
    fun overlappingStoresProtectDatabaseUntilLastClose() = withDatabase { path ->
        val first = ChatStore(path)
        try {
            assertNotNull(first.loaded.await())
            reopen(path) { state ->
                assertEquals(StartupState.Ready, state.startup)
                first.close().join()
                assertFails { File(path).exportSnapshot(ByteArrayOutputStream()) }
            }
        } finally {
            first.close().join()
        }
        File(path).exportSnapshot(ByteArrayOutputStream())
    }

    @Test
    fun snapshotReadsClosedDatabaseAndItsSidecarsWithoutModifyingThem() = withEmptyDatabase { path ->
        val db = File(path)
        val files = listOf("", "-wal", "-shm", "-journal").map { File(path + it).apply { writeText("数据$it") } }
        val output = ByteArrayOutputStream()
        db.exportSnapshot(output)
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            for (file in files) {
                assertEquals(file.name, zip.nextEntry.name)
                assertContentEquals(file.readBytes(), zip.readBytes())
            }
            assertNull(zip.nextEntry)
        }
    }

    @Test
    fun interruptedBeforeSwitchRestoresOriginalFilesBeforeOpeningRoom() = withDatabase { path ->
        val db = File(path)
        val pending = File("$path.restoring").apply { mkdir() }
        pending.resolve("replacement").writeText("未切换的新库")
        BundledSQLiteDriver().open(path).use { connection ->
            connection.execSQL("PRAGMA journal_mode=WAL")
            connection.execSQL("PRAGMA wal_autocheckpoint=0")
            connection.execSQL("UPDATE chat SET title='最新写入' WHERE title='东岸来信'")
            db.copyTo(pending.resolve(db.name))
            File("$path-wal").copyTo(pending.resolve(db.name + "-wal"))
        }
        assertTrue(db.delete())
        reopen(path) { assertTrue(it.chats.any { chat -> chat.title == "最新写入" }) }
        assertFalse(pending.exists())
    }

    @Test
    fun interruptedAfterSwitchArchivesOldDatabaseWithoutApplyingItsJournal() = withDatabase { path ->
        val db = File(path)
        val pending = File("$path.restoring").apply { mkdir() }
        pending.resolve(db.name).writeText("旧库")
        pending.resolve(db.name + "-journal").writeText("旧事务")
        reopen(path) { assertTrue(it.chats.any { chat -> chat.title == "东岸来信" }) }
        assertFalse(pending.exists())
        val saved = db.parentFile.listFiles()!!.single { it.name.startsWith("before-restore-") }
        assertEquals("旧库", saved.resolve(db.name).readText())
        assertEquals("旧事务", saved.resolve(db.name + "-journal").readText())
    }

    @Test
    fun activeDatabaseCannotBeClearedOrReplaced() = withDatabase { path ->
        reopen(path) { state ->
            val output = ByteArrayOutputStream()
            assertTrue(state.exportData(state.backupOptions(listOf(BackupGroup.Chats)), output))
            assertFails { clearDatabase(path) }
            assertFails { File(path).exportSnapshot(ByteArrayOutputStream()) }
            val backup = DataBackup { output.toByteArray().inputStream() }
            assertFails { File(path).restoreBackup(backup, ::ChatStore) }
            assertFalse(File("$path.restoring").exists())
        }
        reopen(path) { assertTrue(it.chats.any { chat -> chat.title == "东岸来信" }) }
    }

    @Test
    fun partialBackupKeepsUnselectedChatsInReopenableOriginal() = withDatabase { path ->
        val output = ByteArrayOutputStream()
        reopen(path) { state ->
            state.current.draft = "未备份的草稿"
            state.retryCount(4)
            assertTrue(state.exportData(state.backupOptions(listOf(BackupGroup.Preferences)), output))
        }
        val db = File(path)
        db.restoreBackup(DataBackup { output.toByteArray().inputStream() }, ::ChatStore)
        reopen(path) { state ->
            assertEquals(4, state.library.retries)
            assertTrue(state.chats.none { it.draft == "未备份的草稿" })
        }
        val saved = db.parentFile.listFiles()!!.single { it.name.startsWith("before-restore-") }
        reopen(saved.resolve(db.name).path) { state ->
            assertTrue(state.chats.any { it.draft == "未备份的草稿" })
            assertTrue(state.chats.any { it.title == "东岸来信" })
        }
    }

    @Test
    fun restoreReopensSavedChatAndKeepsOriginalDatabase() = withDatabase { path ->
        val output = ByteArrayOutputStream()
        reopen(path) { state ->
            state.current.draft = "靠岸"
            assertTrue(state.exportData(state.backupOptions(listOf(BackupGroup.Chats)), output))
        }
        val old = "无法打开的原库"
        val database = File(path).apply { writeText(old) }
        val store = ChatStore(path)
        val app = AppState(false, store)
        try {
            app.restore()
            val failure = assertIs<StartupState.Failed>(app.startup)
            assertContains(failure.details, "Exception")
            assertFalse(old in failure.details)
            assertTrue(store.close().isCompleted)
            val wal = File("$path-wal").apply { writeText("未合并的事务") }
            val bytes = output.toByteArray().dropLast(22).toByteArray()
            val incomplete = DataBackup { bytes.inputStream() }
            assertFails { database.restoreBackup(incomplete, ::ChatStore) }
            assertEquals(old, database.readText())
            assertEquals("未合并的事务", wal.readText())
            database.restoreBackup(DataBackup { output.toByteArray().inputStream() }, ::ChatStore)
            val saved = database.parentFile.listFiles()!!.single { it.name.startsWith("before-restore-") }
            assertEquals(old, saved.resolve(database.name).readText())
            assertEquals("未合并的事务", saved.resolve(wal.name).readText())
            assertFalse(wal.exists())
            reopen(path) { restored ->
                assertEquals(StartupState.Ready, restored.startup)
                assertTrue(restored.chats.any { it.draft == "靠岸" })
            }
        } finally {
            store.closeAfter(app)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun detailsCopyExactlyTheDisplayedTrace() {
        val details = StartupState.Failed("本地存储操作失败，请重试。", IllegalStateException("私人内容")).details
        var copied: String? = null
        ImageComposeScene(320, 640) {
            val clipboard = object : ClipboardManager by LocalClipboardManager.current {
                override fun setText(annotatedString: AnnotatedString) { copied = annotatedString.text }
            }
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                LuminaTheme(false, AppearanceSettings()) { ErrorDetailsButton(details) }
            }
        }.use { scene ->
            fun node(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label }
            scene.render(0L).close()
            assertTrue(node("查看详情").config[SemanticsActions.OnClick].action!!())
            repeat(12) { scene.render((it + 1) * 16_666_667L).close() }
            node(details)
            assertTrue(node("复制错误信息").config[SemanticsActions.OnClick].action!!())
            assertEquals(details, copied)
            assertFalse("私人内容" in details)
        }
    }

    @Test
    fun safeModeOffersRecoveryWithoutCopyingPrivateErrorText() = withEmptyDatabase { path ->
        val failure = StartupState.Failed("无法读取本地数据", IllegalArgumentException("私人内容"))
        assertFalse("私人内容" in failure.details)
        for ((dark, seed) in listOf(false to 0, true to 0, false to 0xff915230.toInt())) {
            var retried = false
            ImageComposeScene(320, 640) {
                LuminaTheme(dark, AppearanceSettings(seed = seed)) {
                    StartupRecoveryScreen(failure, path, ::ChatStore, this@withEmptyDatabase, { retried = true }, null)
                }
            }.use { scene ->
                scene.render(0L).close()
                val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                for (label in listOf("安全模式", "重新启动", "导出数据库快照", "从备份恢复", "查看详情", "复制错误信息")) {
                    val node = nodes.single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label }
                    assertTrue(node.boundsInRoot.width > 0 && node.boundsInRoot.right <= 320)
                    if (label == "重新启动") assertTrue(node.config[SemanticsActions.OnClick].action!!())
                }
                assertTrue(retried)
            }
        }
    }
}
