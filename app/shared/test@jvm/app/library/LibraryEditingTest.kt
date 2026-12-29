package io.github.kineks0_0.luminaweave.app.library

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.*

class LibraryEditingTest {
    @Test
    fun backupRestoresOnlySelectedDrafts() = withEmptyDatabase { path ->
        val output = ByteArrayOutputStream()
        val unfinished = EntryDraft(WorldEntry("春季", "待补关键词"), order = "1e")
        reopen(path) { state ->
            val role = Role("r", "旅人")
            assertTrue(state.saveCharacter(CharacterDraft(role), false, draftName = ""))
            for (id in listOf("a", "b")) {
                assertTrue(state.saveBook(WorldBook(id, id)))
                assertTrue(state.saveEntry(id, 0, unfinished))
            }
            val options = state.backupOptions().filterKeys { it == BackupGroup.Books || it == BackupGroup.Characters }
            assertTrue(state.exportData(options, output))
            assertTrue(state.saveEntry("a", 0, null))
            assertTrue(state.saveEntry("b", 0, null))
            assertTrue(state.saveCharacter(CharacterDraft(role), false))
        }
        reopen(path) { state ->
            val backup = DataBackup { output.toByteArray().inputStream() }
            val selected = backup.options + (BackupGroup.Books to mapOf("a" to "a"))
            assertTrue(state.importData(backup, selected))
            assertEquals(unfinished, state.library.drafts("a").entries[0])
            assertTrue(state.library.drafts("b").entries.isEmpty())
            assertEquals("", state.library.drafts("r").name)
        }
    }

    @Test
    fun olderBackupKeepsLocalDraftSeparateFromRestoredEntry() = withEmptyDatabase { path ->
        val archive = ByteArrayOutputStream()
        val old = ByteArrayOutputStream()
        val entry = WorldEntry("地点", "码头", constant = true)
        val pending = EntryDraft(WorldEntry("天气", "未完成"))
        reopen(path) { state ->
            assertTrue(state.saveBook(WorldBook("b", "都市", listOf(entry))))
            assertTrue(state.exportData(state.backupOptions().filterKeys { it == BackupGroup.Books }, archive))
            assertTrue(state.saveEntry("b", 0, pending))
        }
        ZipInputStream(archive.toByteArray().inputStream()).use { input ->
            ZipOutputStream(old).use { output ->
                while (true) {
                    val section = input.nextEntry ?: break
                    if (section.name.endsWith("/editor_draft")) continue
                    output.putNextEntry(ZipEntry(section.name))
                    input.copyTo(output)
                }
            }
        }
        reopen(path) { state ->
            val backup = DataBackup { old.toByteArray().inputStream() }
            assertTrue(state.importData(backup, backup.options))
            assertEquals(mapOf(1 to pending), state.library.drafts("b").entries)
        }
        reopen(path) { state ->
            assertEquals(entry, state.library.book("b").entries.single())
            assertEquals(mapOf(1 to pending), state.library.drafts("b").entries)
        }
    }

    @Test
    fun singleEntryWritesLeaveOtherEntriesAndPendingDraftsIntact() = withEmptyDatabase { path ->
        val first = WorldEntry("地点", "海岛", constant = true)
        val pending = EntryDraft(WorldEntry("未完成"))
        val next = first.copy(title = "天气", rules = EntryRules(sticky = 2))
        reopen(path) { state ->
            assertTrue(state.saveBook(WorldBook("b", "都市", listOf(first))))
            assertTrue(state.saveEntry("b", 1, pending))
            assertTrue(state.saveEntry("b", 2, EntryDraft(WorldEntry("第二份"))))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER keep_first BEFORE DELETE ON book_entry
                WHEN OLD.position=0 BEGIN SELECT RAISE(ABORT, 'unexpected delete'); END""")
        }
        reopen(path) { state ->
            assertTrue(state.saveEntry("b", 2, EntryDraft(next)))
            assertTrue(state.toggleEntry("b", 1, false))
            assertTrue(state.saveEntry("b", 1, EntryDraft(next.copy(enabled = false, rules = EntryRules(delay = 5)))))
        }
        reopen(path) { state ->
            assertEquals(listOf(first, next.copy(enabled = false, rules = EntryRules(delay = 5))),
                state.library.book("b").entries)
            assertEquals(mapOf(2 to pending), state.library.drafts("b").entries)
        }
    }

    @Test
    fun draftsFollowEntriesAndRespectTheLatestSwitch() = withEmptyDatabase { path ->
        val entry = WorldEntry("时间", "有效正文", listOf("时间"))
        val draft = EntryDraft(entry.copy(keys = emptyList(), text = "更新", rules = EntryRules(sticky = 3)),
            secondary = "次日", depth = "8", order = "2")
        reopen(path) { state ->
            assertTrue(state.saveBook(WorldBook("b", "都市", listOf(entry.copy(title = "地点"), entry))))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("DROP TABLE editor_draft")
            db.execSQL("PRAGMA user_version = 23")
        }
        reopen(path) { state ->
            assertEquals(entry, state.library.worldBooks.getValue("b").entries[1])
            assertTrue(state.saveEntry("b", 1, draft))
            assertTrue(state.saveEntry("b", 0, null))
        }
        reopen(path) { state ->
            assertEquals(entry, state.library.worldBooks.getValue("b").entries.single())
            assertEquals(draft, state.library.drafts("b").entries[0])
            assertTrue(state.toggleEntry("b", 0, false))
        }
        reopen(path) { state ->
            val saved = state.library.drafts("b").entries.getValue(0)
            assertFalse(saved.entry.enabled)
            assertTrue(state.saveEntry("b", 0, saved.copy(keyword = "天亮")))
        }
        reopen(path) { state ->
            val saved = state.library.worldBooks.getValue("b").entries.single()
            assertFalse(saved.enabled)
            assertEquals(listOf("天亮"), saved.keys)
            assertEquals(listOf("次日"), saved.secondaryKeys)
            assertEquals(8, saved.scanDepth)
            assertEquals(2.0, saved.insertionOrder)
            assertEquals(3, saved.rules.sticky)
            assertTrue(state.library.drafts("b").entries.isEmpty())
        }
    }

    @Test
    fun newEntryStaysLocalUntilValidAndCanBeDeleted() = withEmptyDatabase { path ->
        val draft = EntryDraft(WorldEntry("天气", "晴", constant = true, position = BookPosition.Outlet), order = "1e")
        assertEquals(EntryIssue.Outlet, draft.issue)
        reopen(path) { state ->
            assertTrue(state.saveBook(WorldBook("b", "都市")))
            assertTrue(state.saveEntry("b", 0, draft))
        }
        reopen(path) { state ->
            assertTrue(state.library.worldBooks.getValue("b").entries.isEmpty())
            val partial = state.library.drafts("b").entries.getValue(0).copy(entry = draft.entry.copy(position = BookPosition.Default))
            assertEquals(EntryIssue.Order, partial.issue)
            assertTrue(state.saveEntry("b", 0, partial.copy(order = "10")))
            assertTrue(state.saveEntry("b", 0, partial.copy(order = "11")))
            assertEquals(11.0, state.library.worldBooks.getValue("b").entries.single().insertionOrder)
            assertTrue(state.saveEntry("b", 0, draft))
            assertTrue(state.saveEntry("b", 0, null))
        }
        reopen(path) { state ->
            assertTrue(state.library.worldBooks.getValue("b").entries.isEmpty())
            assertTrue(state.library.drafts("b").entries.isEmpty())
        }
    }

    @Test
    fun autoSavingOpeningPreservesFirstOwnerOfBook() = withDatabase { path ->
        reopen(path) { state ->
            val draft = state.characterFor(state.library.role("Lan")).withOpening("新的开场白")
            assertTrue(state.saveCharacter(draft, false, keepEditing = true))
            assertEquals(listOf("Lan", "Nan"), state.library.owners("port").toList())
        }
        reopen(path) { state ->
            assertEquals(listOf("Lan", "Nan"), state.library.owners("port").toList())
            assertEquals("新的开场白", state.library.role("Lan").opening)
        }
    }

    @Test
    fun editingThirdOpeningKeepsDefaultHistoryAndLinks() = withEmptyDatabase { path ->
        val role = Role("r", "都市", openings = listOf("一", "二", "三"))
        reopen(path) { state ->
            assertTrue(state.saveBook(WorldBook("b", "都市")))
            assertTrue(state.saveCharacter(CharacterDraft(role, listOf("b")), false))
            state.start(role, 2)
            state.editCharacter(role)
            val draft = state.characterDraft!!.withOpening("{{char}}四", 2)
            state.characterDraft = draft
            assertTrue(state.saveCharacter(draft, false, keepEditing = true))
            assertEquals("三", state.current.messages.single().text)
            assertEquals(listOf(0, 1, 3), state.characterDraft!!.role.openingIds)
        }
        reopen(path) { state ->
            val saved = state.library.role("r")
            assertEquals(0, saved.defaultOpening)
            assertEquals("{{char}}四", saved.openings[2])
            assertEquals(setOf("r"), state.library.owners("b"))
        }
    }
}
