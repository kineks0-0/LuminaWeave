package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.data.local.ChatStore
import io.github.kineks0_0.luminaweave.data.local.deleteSelection
import io.github.kineks0_0.luminaweave.data.local.history
import io.github.kineks0_0.luminaweave.data.local.saveCharacter
import io.github.kineks0_0.luminaweave.data.local.setChatPlugin
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class ChatStoreTest {
    @Test
    fun copyInMemoryKeepsDraftAndBranchChangesLocal() = runBlocking {
        val state = sampleState()
        val source = state.chats.single { it.title == "东岸来信" }
        source.draft = "原草稿"
        state.copyChat(source).join()
        val copy = state.current
        assertEquals("原草稿", copy.draft)
        copy.draft = "新草稿"
        copy.select(copy.branches.last())
        assertEquals("原草稿", source.draft)
        assertEquals(1, source.active.id)
        assertEquals(2, copy.active.id)
    }

    @Test
    fun copyKeepsOriginalSettingsAndRespectsLaterNavigation() = withDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        val release = CompletableDeferred<Unit>()
        try {
            state.restore()
            val source = state.sessions.single { it.title == "东岸来信" }
            state.open(source)
            val settings = state.plugins.native.storage("test", source.id)
            settings.put("name", "东岸")
            store.writer.enqueue { release.await() }
            val write = launch(start = CoroutineStart.UNDISPATCHED) {
                state.plugins.native.log(source).append(source.messages, listOf(Change(null, "信使来访")))
            }
            val job = state.copyChat(source)
            settings.put("name", "西岸")
            state.start(Role.Lan)
            val selected = state.current
            release.complete(Unit)
            write.join()
            job.join()
            assertEquals(selected, state.current)
            val copy = state.sessions.single { it.title == "东岸来信 副本" }
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals("信使来访", state.plugins.native.log(copy).at(copy.messages).single().content)
        } finally {
            release.complete(Unit)
            store.closeAfter(state)
        }
        reopen(path) { restored ->
            val copy = restored.sessions.single { it.title == "东岸来信 副本" }
            assertEquals("东岸", restored.plugins.native.storage("test", copy.id).get("name"))
            restored.open(copy)
            assertEquals("信使来访", restored.plugins.native.log(copy).at(copy.messages).single().content)
        }
    }

    @Test
    fun failedCopyLeavesNoSessionOrBindings() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_copy BEFORE INSERT ON message
                BEGIN SELECT RAISE(ABORT, 'reject copy'); END""")
        }
        reopen(path) { state ->
            val before = state.chats.toList()
            val presets = state.library.presetIds.toMap()
            state.copyChat(state.sessions.single { it.title == "东岸来信" }).join()
            assertTrue(state.operationFailed)
            assertEquals(before, state.chats.toList())
            assertEquals(presets, state.library.presetIds.toMap())
            assertFalse(state.saving)
        }
        reopen(path) { state -> assertFalse(state.sessions.any { it.title.endsWith("副本") }) }
    }

    @Test
    fun copyUnopenedChatPreservesBranchesAndKeepsEditsIndependent() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.single { it.title == "东岸来信" }
            state.open(chat)
            chat.select(chat.branches.last(), chat.messages.first().id)
            chat.draft = "待发送"
            state.plugins.native.storage("test", chat.id).put("name", "东岸")
            state.art.update(Illustration(chat.id, 1, 0, "信封"), byteArrayOf(1))
            state.open(state.chats.last())
        }
        reopen(path) { state ->
            val source = state.chats.single { it.title == "东岸来信" }
            assertFalse(source.historyLoaded)
            state.copyChat(source).join()
            val copy = state.current
            assertEquals("东岸来信 副本", copy.title)
            assertEquals(2, copy.branches.size)
            assertEquals(source.active.id, copy.active.id)
            assertEquals(source.historyPosition, copy.historyPosition)
            assertTrue(copy.active.messages.last().text.contains("西岸"))
            assertEquals("待发送", copy.draft)
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals(copy.id, state.art.list(copy.id, 1).single().chat)
            copy.draft = "新草稿"
            assertTrue(copy.editMessage(copy.messages.single(), "新的问题"))
        }
        reopen(path) { state ->
            val copy = state.current
            assertEquals("新草稿", copy.draft)
            assertEquals("新的问题", copy.messages.single().text)
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals("信封", state.art.list(copy.id, 1).single().prompt)
            val source = state.chats.single { it.title == "东岸来信" }
            state.open(source)
            assertEquals("待发送", source.draft)
            assertEquals("那寄信的人是谁？", source.messages.single().text)
        }
    }

    @Test
    fun upgradeKeepsOldMessagesAndStoresNewTimestamps() = withDatabase { path ->
        reopen(path) { it.start(Role.Lan); it.current.draft = "未发送" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE chat DROP COLUMN status")
            db.execSQL("ALTER TABLE model_config DROP COLUMN tokenizer")
            db.execSQL("ALTER TABLE message DROP COLUMN sentAt")
            db.execSQL("PRAGMA user_version = 16")
        }
        reopen(path) { state ->
            assertEquals(Role.Lan.opening, state.current.messages.single().text)
            assertNull(state.current.messages.single().sentAt)
            state.configureModel()
            state.start(Role.Lan)
            val chat = state.current
            chat.draft = "你好"
            coroutineScope { chat.send(this) }
        }
        reopen(path) { state ->
            val messages = state.current.messages
            assertEquals(3, messages.size)
            assertTrue(messages.all { it.sentAt != null })
        }
    }

    @Test
    fun failedChatDeletionRollsBackMessagesAndPluginSettings() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_delete BEFORE DELETE ON chat
                BEGIN SELECT RAISE(ABORT, 'reject deletion'); END""")
        }
        val store = ChatStore(path)
        try {
            val chat = checkNotNull(store.loaded.await()).chats.single { it.title == "东岸来信" }
            assertTrue(store.setChatPlugin(chat.id, "timeline", true))
            assertFalse(store.deleteSelection(listOf(chat.id), emptyList(), null, false))
        } finally {
            store.close().join()
        }
        val reopened = ChatStore(path)
        try {
            val saved = checkNotNull(reopened.loaded.await())
            val chat = saved.chats.single { it.title == "东岸来信" }
            val paths = checkNotNull(reopened.history(chat.id, chat.role)).paths
            assertEquals(2, paths.size)
            assertEquals("寄信的人，是你自己。", paths.first().messages.last().text)
            assertEquals(true, saved.pluginOverrides["timeline" to chat.id])
        } finally {
            reopened.close().join()
        }
    }

    @Test
    fun restoreLoadsOnlyCurrentHistoryAndPreviewsTheSelectedNode() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(listOf(state.current), state.chats.filter { it.historyLoaded })
            val chat = state.chats.first { it.title == "东岸来信" }
            assertEquals("寄信的人，是你自己。", chat.sessionPreview)
            assertTrue(chat.branches.all { it.messages.isEmpty() })
            state.open(chat)
            assertEquals(2, chat.messages.size)
            chat.select(chat.branches.last(), chat.messages.first().id)
            state.open(state.chats.last())
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            assertFalse(chat.historyLoaded)
            assertEquals("那寄信的人是谁？", chat.sessionPreview)
            assertTrue(state.deleteChat(state.current))
            assertEquals(chat, state.current)
            assertTrue(chat.historyLoaded)
            assertEquals("那寄信的人是谁？", chat.messages.single().text)
            assertTrue(chat.active.messages.last().text.contains("西岸"))
        }
    }

    @Test
    fun removedPluginColumnDoesNotBlockChatRestore() = withEmptyDatabase { path ->
        reopen(path) { it.current.draft = "保留草稿" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("PRAGMA user_version = 14")
            db.execSQL("ALTER TABLE plugin_setting ADD COLUMN grants TEXT")
            db.execSQL("INSERT INTO plugin_setting(plugin, defaultEnabled) VALUES('sample', 1)")
        }
        reopen(path) { assertEquals("保留草稿", it.current.draft) }
        BundledSQLiteDriver().open(path).use { db ->
            db.prepare("SELECT defaultEnabled FROM plugin_setting WHERE plugin='sample'").use {
                assertTrue(it.step())
                assertTrue(it.getBoolean(0))
            }
        }
    }

    @Test
    fun closingDrainsDraftUpdatesInOrder() = withEmptyDatabase { path ->
        reopen(path) { state ->
            repeat(20) { state.current.draft = "草稿 $it" }
        }
        reopen(path) { state -> assertEquals("草稿 19", state.current.draft) }
    }

    @Test
    fun failedBookLinkRollsBackTheCharacterEdit() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        try {
            assertTrue(store.saveCharacter(CharacterDraft(Role.Lan)))
            val edited = Role.Lan.copy(title = "修改后的名字")
            assertFalse(store.saveCharacter(CharacterDraft(edited, linkedBooks = listOf("port", "port"))))
            assertFalse(store.failed)
            assertTrue(store.saveCharacter(CharacterDraft(Role.Nan)))
        } finally {
            store.close().join()
        }
        reopen(path) { state ->
            assertEquals(Role.Lan.title, state.library.role(Role.Lan.id).title)
            assertEquals(Role.Nan.title, state.library.role(Role.Nan.id).title)
            assertTrue(state.library.books.isEmpty())
        }
    }
}
