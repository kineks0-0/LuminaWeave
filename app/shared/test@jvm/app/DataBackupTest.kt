package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.test.*

class DataBackupTest {
    private suspend fun AppState.archive(vararg groups: BackupGroup): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(exportData(backupOptions().filterKeys { it in groups }, out))
        return out.toByteArray()
    }

    @Test
    fun restorePreservesDraftAndHiddenChatsAcrossRestart() = withDatabase { path ->
        reopen(path) { it.current.draft = "待发送" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("UPDATE chat SET status='Hidden' WHERE role='Yuan'")
        }
        lateinit var bytes: ByteArray
        reopen(path) { bytes = it.archive(BackupGroup.Chats) }
        val backup = DataBackup { bytes.inputStream() }
        val target = "$path.new"
        reopen(target) { state ->
            assertTrue(state.importData(backup, backup.options))
        }
        reopen(target) { state ->
            val draft = state.chats.single { it.status == ChatStatus.Draft }
            assertEquals("待发送", draft.draft)
            assertTrue(state.chats.any { it.role.id == "Yuan" && it.status == ChatStatus.Hidden })
            assertTrue(state.sessions.none { it.role.id == "Yuan" || it.draft == "待发送" })
            assertTrue(state.importData(backup, backup.options))
            assertEquals(1, state.chats.count { it.status == ChatStatus.Draft })
            assertEquals(2, state.chats.count { it.draft == "待发送" })
        }
    }

    @Test
    fun selectedChatsIncludeMissingRolesAndKeepLocalData() = withDatabase { path ->
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            bytes = state.archive(BackupGroup.Chats)
        }
        val backup = DataBackup { bytes.inputStream() }
        assertEquals(setOf(BackupGroup.Chats), backup.groups)
        val target = "$path.new"
        reopen(target) { state ->
            val local = state.current.id
            assertTrue(state.importData(backup, backup.options))
            assertEquals(Appearance.System, state.appearance)
            assertTrue(state.chats.any { it.id == local })
            assertEquals(1, state.chats.count { it.title == "东岸来信" })
            assertTrue(state.library.profiles.isEmpty())
        }
        reopen(target) { state ->
            val chat = state.chats.single { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            assertEquals("阿岚", chat.role.title)
            assertEquals(2, chat.branches.size)
            assertEquals("寄信的人，是你自己。", chat.messages.last().text)
        }
    }

    @Test
    fun emptyServiceCanBeBackedUpWithoutCredentials() = withDatabase { path ->
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            state.updateService(ChatService("empty", "Example", "https://example.com/v1", "private-key"))
            bytes = state.archive(BackupGroup.Models)
        }
        val backup = DataBackup { bytes.inputStream() }
        reopen("$path.new") { state ->
            assertTrue(state.importData(backup, backup.options))
            val saved = state.library.services.getValue("empty")
            assertEquals("Example", saved.name)
            assertTrue(saved.needsKey)
            assertTrue(state.library.configs.isEmpty())
        }
    }

    @Test
    fun fullBackupSupportsPartialRestoreAndOmitsCredentials() = withDatabase { path ->
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            state.retryCount(4)
            val image = LibraryImage.Bytes(byteArrayOf(1, 2, 3))
            val book = WorldBook("testBook", "世界", listOf(WorldEntry(text = "测试内容")), cover = image)
            assertTrue(state.saveBook(book, setOf("Lan"), global = true))
            assertTrue(state.savePersona(Persona("testPersona", "新身份", avatar = image), true, listOf(book.id)))
            val service = ChatService("test", "Example", "https://example.com/v1", "private-key")
            val model = ChatModel("example", service.id, "chat", 8192, 1024)
            state.configureModel(model.item("Test"), service, model)
            state.copyPreset(state.library.preset(0), "备份预设")
            bytes = state.archive(*BackupGroup.entries.toTypedArray())
        }
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (zip.nextEntry != null) {
                val text = zip.readBytes().decodeToString()
                assertFalse(text.contains("private-key") || text.contains("credential") || text.contains("apiKey"))
            }
        }
        val backup = DataBackup { bytes.inputStream() }
        reopen(path) { state ->
            assertTrue(state.importData(backup, backup.options.filterKeys { it == BackupGroup.Models }))
            assertEquals("private-key", state.library.services.getValue("test").key)
        }
        val target = "$path.new"
        reopen(target) { state ->
            assertTrue(state.importData(backup, backup.options.filterKeys { it == BackupGroup.Preferences }))
            assertEquals(Appearance.Dark, state.appearance)
            assertEquals(1, state.chats.size)
            assertTrue(state.library.services.isEmpty())
            assertTrue(state.importData(backup, backup.options))
            assertTrue(state.library.services.getValue("test").needsKey)
            assertTrue(state.library.presets.any { it.title == "备份预设" })
        }
        reopen(target) { state ->
            assertEquals(4, state.library.retries)
            assertEquals("chat", state.library.configs.getValue("example").modelId)
            val book = state.library.worldBooks.getValue("testBook")
            assertContentEquals(byteArrayOf(1, 2, 3), book.cover?.read())
            assertEquals("测试内容", book.entries.single().text)
            assertEquals(setOf("Lan"), state.library.owners(book.id))
            assertEquals("testPersona", state.library.defaultPersona)
            assertEquals(listOf(book.id), state.library.personaBooks["testPersona"])
            assertContentEquals(byteArrayOf(1, 2, 3), state.library.profiles.getValue("testPersona").avatar?.read())
            assertTrue(state.chats.size > 1)
        }
    }

    @Test
    fun invalidInactivePresetRollsBackImport() = withEmptyDatabase { path ->
        reopen(path) { it.copyPreset(it.current.preset, "备用") }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("UPDATE prompt_setting SET blocks='[' WHERE title='备用'")
        }
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            bytes = state.archive(BackupGroup.Presets)
            assertTrue(state.deletePreset(state.library.presets.single { it.title == "备用" }))
        }
        reopen(path) { state ->
            val backup = DataBackup { bytes.inputStream() }
            assertFalse(state.importData(backup, backup.options))
        }
        reopen(path) { state -> assertTrue(state.library.presets.none { it.title == "备用" }) }
    }

    @Test
    fun truncatedArchiveRollsBackPreferencesAndChats() = withDatabase { path ->
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            val bytes = state.archive(BackupGroup.Preferences, BackupGroup.Chats, BackupGroup.Characters)
            val backup = DataBackup { bytes.inputStream(0, bytes.size / 3) }
            state.changeAppearance(Appearance.Light)
            val count = state.chats.size
            assertFalse(state.importData(backup, backup.options))
            assertEquals(Appearance.Light, state.appearance)
            assertEquals(count, state.chats.size)
        }
        reopen(path) { state ->
            assertEquals(Appearance.Light, state.appearance)
            assertEquals(1, state.chats.count { it.title == "东岸来信" })
        }
    }

    @Test
    fun defaultsRestoreWithoutChangingOtherGroups() = withEmptyDatabase { path ->
        reopen(path) { state ->
            val bytes = state.archive(BackupGroup.Preferences)
            val backup = DataBackup { bytes.inputStream() }
            state.changeAppearance(Appearance.Dark)
            state.retryCount(7)
            state.copyPreset(state.library.preset(0), "保留")
            assertFailsWith<IllegalArgumentException> { state.importData(backup, backup.options.filterKeys { it == BackupGroup.Chats }) }
            assertTrue(state.importData(backup, backup.options))
            assertEquals(Appearance.System, state.appearance)
            assertEquals(1, state.library.retries)
            assertTrue(state.library.presets.any { it.title == "保留" })
        }
    }

    @Test
    fun individualItemsFilterBothArchiveAndRestore() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            state.retryCount(5)
            val choices = state.backupOptions()
            val selected = mapOf(
                BackupGroup.Preferences to choices.getValue(BackupGroup.Preferences).filterKeys { it == "display" },
                BackupGroup.Books to choices.getValue(BackupGroup.Books).filterKeys { it == "port" },
                BackupGroup.Characters to choices.getValue(BackupGroup.Characters).filterKeys { it == "Lan" || it == "Nan" },
                BackupGroup.Chats to choices.getValue(BackupGroup.Chats).filterValues { it == "东岸来信" }
            )
            assertTrue(state.exportData(selected, out))
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        assertEquals(setOf("port"), backup.options.getValue(BackupGroup.Books).keys)
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (zip.nextEntry != null) {
                val text = zip.readBytes().decodeToString()
                assertFalse("知夏" in text || "信使行会" in text || "末班渡船" in text || "retries" in text)
            }
        }
        reopen("$path.other") { state ->
            state.retryCount(3)
            val roles = backup.options.getValue(BackupGroup.Characters)
            val selected = backup.options.toggle(BackupGroup.Characters, roles, "Nan")
            assertTrue(state.importData(backup, selected))
            assertEquals(Appearance.Dark, state.appearance)
            assertEquals(3, state.library.retries)
            assertEquals("阿岚", state.library.role("Lan").title)
            assertNull(state.library.name("Nan"))
            assertEquals(setOf("Lan"), state.library.owners("port"))
            assertEquals(2, state.chats.size)
        }
    }

    @Test
    fun exportKeysOnlyForSelectedServicesAndKeepExistingKeys() = withEmptyDatabase { path ->
        val out = ByteArrayOutputStream()
        reopen(path) { state ->
            for (id in listOf("first", "second")) {
                val service = ChatService(id, id, "https://$id.example.com/v1", "$id-secret")
                val model = ChatModel("model-$id", id, "chat", 8192, 1024)
                state.configureModel(model.item(id), service, model)
            }
            val models = state.backupOptions().getValue(BackupGroup.Models).filterKeys { it == "model-first" }
            assertTrue(state.exportData(mapOf(BackupGroup.Models to models), out, includeKeys = true))
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        reopen("$path.new") { state ->
            assertTrue(state.importData(backup, backup.options))
            val service = state.library.services.values.single()
            assertEquals("first-secret", service.key)
            state.updateService(ChatService(service.id, service.name, service.url, "local-secret"))
            assertTrue(state.importData(backup, backup.options))
            assertEquals("local-secret", state.library.services.values.single().key)
        }
    }
}
