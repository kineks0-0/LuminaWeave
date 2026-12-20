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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.coroutineScope

class ChatStoreTest {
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
