package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.data.local.ChatStore
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatStoreTest {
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
        } finally {
            store.close().join()
        }
        reopen(path) { state ->
            assertEquals(Role.Lan.title, state.library.role(Role.Lan.id).title)
            assertTrue(state.library.books.isEmpty())
        }
    }
}
