package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class MemoryHistoryTest {
    @Test fun turnsKeepEveryWriteAtTheSameNodeAndRespectTheReadingPosition() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val (a, b) = chat.branches
        val path = a.messages
        log.append(path.take(20), listOf(Change(null, "周五", "/约定/")))
        log.append(path.take(21), listOf(Change(null, "周六", "约定"), Change(null, "周日", "约定"),
            Change(null, "提醒", "约定/备注")), evidence = MemorySource(17..20))
        log.append(path.take(110), listOf(Change("M1", null)))
        log.append(b.messages.take(110), listOf(Change("M1", "下个月")))
        val history = log.history(log.position(chat))
        val (last, earlier) = history.turns()
        assertEquals(109..110, last.range)
        assertEquals("周日", last.changes.single().before?.content)
        assertEquals("遗忘", last.changes.single().action)
        assertEquals(19..20, earlier.range)
        assertEquals(listOf("新增", "更新", "更新", "新增"), earlier.changes.map { it.action })
        assertEquals(17..20, earlier.changes.last().source?.range)
        assertTrue(earlier.changes.first().manual)
        assertEquals(listOf("周日", "周六", "周五"), history.versions(" /约定/ ").map { it.after?.content })
        assertEquals("下个月", log.history(log.position(chat, b)).versions("约定").first().after?.content)
        chat.select(a, 20)
        assertEquals("周五", log.history(log.position(chat)).revisions.single().after?.content)
        assertFalse(log.restore(chat, history, history.versions("约定").first()))
        chat.select(a)
        assertTrue(log.restore(chat, history, history.versions("约定")[1]))
        assertEquals(listOf("提醒", "周六"), log.at(path).map { it.content })
        assertEquals("下个月", log.at(b.messages).last().content)
        assertFalse(log.restore(chat, history, history.versions("约定").last()))
    }

    @Test fun historicalRestorationPreservesLaterWritesAndRejectsAnOutdatedPreview() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周一", "约定")))
        log.append(path.take(40), listOf(Change("M1", "周二")))
        log.append(path.take(110), listOf(Change("M1", "周三")))
        chat.select(chat.active, 60)
        val history = log.history(log.position(chat))
        assertTrue(log.restore(chat, history, history.revisions.first()))
        assertFalse(log.append(chat.messages, listOf(Change(null, "周四", "约定")),
            expectedSequence = history.position.sequence))
        assertEquals("周一", log.position(chat).entries.single().fact.content)
        chat.select(chat.active)
        val full = log.history(log.position(chat))
        assertEquals(listOf(110, 60, 40, 20), full.versions("约定").map { it.recordedAt })
        assertEquals("周一", full.revisions.last().before?.content)
        assertEquals("周三", full.position.entries.single().fact.content)
    }

    @Test fun restoringAPathLeavesAnEarlierMoveIntactWhenReplayed() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五", "约定")))
        log.append(path.take(40), listOf(Change("M1", "周六")))
        val history = log.history(log.position(chat))
        assertTrue(log.restore(chat, history, history.revisions.first()))
        log.append(path.take(60), listOf(Change("M1", null, "改期")))
        assertEquals(mapOf("改期" to "周六", "约定" to "周五"), log.at(path).associate { it.path to it.content })
        log.append(path.take(70), listOf(Change(null, "周日", "约定")))
        val target = log.at(path.take(70)).single { it.path == "约定" }
        val revision = log.history(log.position(chat)).revisions.last()
        assertEquals(target, revision.before)
        assertEquals(target.id, revision.after?.id)
        assertEquals("周六", log.at(path).single { it.path == "改期" }.content)
    }

    @Test fun restoringAMovedExtractionKeepsItsOriginalPromptFilters() = runBlocking {
        val app = AppState(false)
        val chat = app.harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        val rule = RegexScript(find = "<状态>.*?</状态>", promptOnly = true)
        app.library.globalScripts = listOf(rule)
        val source = chat.messageContext().source(61..63)
        assertTrue(source.filtered.isNotEmpty())
        log.append(path.take(64), listOf(Change(null, "银钥匙", "旧目录")), evidence = source)
        log.append(path.take(80), listOf(Change("M1", null, "新目录")))
        log.append(path.take(100), listOf(Change("M1", "金钥匙")))
        val history = log.history(log.position(chat))
        assertTrue(log.restore(chat, history, history.versions("新目录").last()))
        assertEquals("银钥匙", log.available(chat.messageContext()).single().content)
        app.library.globalScripts = emptyList()
        assertTrue(log.available(chat.messageContext()).isEmpty())
    }

    @Test fun restoredManualTextRespectsHiddenMessagesIndependentlyOfPromptRegex() = runBlocking {
        val app = AppState(false)
        val chat = app.harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        app.library.globalScripts = listOf(RegexScript(find = "<状态>.*?</状态>", promptOnly = true))
        log.append(path.take(63), listOf(Change(null, "港口", "约定")))
        assertEquals("港口", log.available(chat.messageContext()).single().content)
        log.append(path.take(80), listOf(Change("M1", "钟楼")))
        val history = log.history(log.position(chat))
        assertTrue(log.restore(chat, history, history.revisions.first()))
        assertEquals("港口", log.available(chat.messageContext()).single().content)
        val hidden = path.toMutableList()
        hidden[62] = hidden[62].copy(extensions = hiddenExtension(0))
        assertTrue(log.available(chat.messageContext(hidden)).isEmpty())
    }

    @Test fun movedAndReplacedPathsHaveIndependentVersions() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五", "约定"), Change(null, "周六", "改期"),
            Change(null, "门票", "约定", "item"), Change(null, "未分类")))
        log.append(path.take(40), listOf(Change("M2", null, "约定")))
        val history = log.history(log.position(chat))
        val move = history.revisions.last()
        assertEquals("移动并覆盖", move.action)
        assertEquals("改期", move.before?.path)
        assertEquals("周五", move.replaced?.content)
        assertEquals("周六", move.after?.content)
        assertEquals(2, history.versions("约定").size)
        assertFalse(log.restore(chat, history, history.revisions[2]))
        assertFalse(log.restore(chat, history, history.revisions[3]))
        assertFalse(log.restore(chat, history, move))
        assertTrue(log.restore(chat, history, history.versions("改期").single()))
        val now = log.history(log.position(chat))
        assertTrue(log.restore(chat, now, now.versions("约定").last()))
        val entries = log.at(path).associateBy { it.id }
        assertEquals("周五", entries.getValue("M1").content)
        assertEquals("门票", entries.getValue("M3").content)
        assertEquals("周六", entries.values.single { it.path == "改期" }.content)
    }

    @Test fun oldDuplicatePathsCanBeRecoveredWithoutCrossingRebuildVersions() = runBlocking {
        val chat = AppState(false).harbor()
        val data = """{"path":"灯塔"}"""
        val log = MemoryLog(chat.id, null, listOf(
            MemoryRow(chat.id, 1, 20, 0, "M1", "红灯", 0, data),
            MemoryRow(chat.id, 2, 20, 0, "M2", "绿灯", 0, data)
        ))
        val history = log.history(log.position(chat))
        val versions = history.versions("灯塔")
        assertEquals("红灯", versions.first().before?.content)
        val draft = log.draft()
        draft.log.append(chat.messages.take(20), listOf(Change(null, "蓝灯", "灯塔")))
        log.switchVersion(chat, chat.active, draft) { _, _ -> }
        assertEquals("蓝灯", log.history(log.position(chat)).revisions.single().after?.content)
        assertFalse(log.restore(chat, history, versions.last()))
        log.switchVersion(chat, chat.active, null) { _, _ -> }
        val original = log.history(log.position(chat))
        assertTrue(log.restore(chat, original, original.versions("灯塔").last()))
        assertEquals("红灯", log.position(chat).entries.single().fact.content)
        assertEquals("M2", log.position(chat).entries.single().fact.id)
    }

    @Test fun replayMasksMappedInventoryFieldsAndKeepsUnclassifiedRowsSeparate() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        log.append(chat.messages, listOf(Change(null, null, table = "item",
            fields = mapOf("name" to "铜钥匙", "owner" to "阿遥", "quantity" to "3")),
            Change("M1", null, fields = mapOf("owner" to "小林")), Change("M1", null),
            Change(null, "周五"), Change(null, "周六")))
        chat.role = chat.role.withInventoryPath(listOf("背包"))
        val history = log.history(log.position(chat))
        val items = history.revisions.flatMap { listOfNotNull(it.before, it.after) }.filter { it.table == "item" }
        assertEquals(2, items.size)
        assertTrue(items.all { it.content == "铜钥匙" && it.fields.keys == setOf("name") })
        assertTrue(history.versions("").isEmpty())
        assertEquals(listOf("周五", "周六"), log.at(chat.messages).map { it.content })
    }

    @Test fun eventsShowThePlaceNameAtTheTimeOfTheChange() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        log.append(chat.messages.take(20), listOf(
            Change(null, "码头", table = "place", fields = mapOf("name" to "旧港")),
            Change(null, "见面", table = "event", fields = mapOf("place" to "M1"))))
        log.append(chat.messages, listOf(Change("M1", null, fields = mapOf("name" to "新港"))))
        val event = log.history(log.position(chat)).revisions[1].after
        assertEquals("场所 旧港 · 见面", event?.content)
        assertEquals("M1", log.at(chat.messages).single { it.table == "event" }.fields["place"])
    }

    @Test fun failedRestoreDoesNotPublishANewVersion() = withDatabase { file ->
        BundledSQLiteDriver().open(file).use {
            it.execSQL("""CREATE TRIGGER reject_restore BEFORE INSERT ON memory_operation
                WHEN NEW.details LIKE '%restoredFrom%' BEGIN SELECT RAISE(ABORT,'reject restore'); END""")
        }
        reopen(file) { app ->
            val chat = app.chats.first { it.title == "东岸来信" }
            assertTrue(app.loadHistory(chat))
            val log = app.plugins.native.log(chat)
            assertTrue(log.append(chat.messages, listOf(Change(null, "红灯", "灯塔"), Change(null, "绿灯", "灯塔"))))
            val history = log.history(log.position(chat))
            assertFalse(log.restore(chat, history, history.versions("灯塔").last()))
            assertEquals(history.position, log.position(chat))
        }
    }

    @Test fun restorationIsANewWriteAndStillHonorsSourceVisibilityAfterRestart() = withEmptyDatabase { file ->
        val store = ChatStore(file)
        val state = AppState(false, store)
        try {
            state.restore()
            val chat = state.harbor()
            store.insert(listOf(chat))
            val log = state.plugins.native.log(chat)
            log.append(chat.messages.take(41), listOf(Change(null, "东码头", "见面")), evidence = MemorySource(39..40))
            log.append(chat.messages.take(63), listOf(Change("M1", "钟楼")))
            chat.select(chat.active, 80)
            val history = log.history(log.position(chat))
            assertEquals(2, history.position.references)
            assertTrue(log.restore(chat, history, history.revisions.first()))
            assertEquals("钟楼", log.at(chat.messages.take(79)).single().content)
            assertEquals("东码头", log.at(chat.branches.last().messages).single().content)
        } finally {
            store.closeAfter(state)
        }
        reopen(file) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            val log = app.plugins.native.log(chat)
            val versions = log.history(log.position(chat)).versions("见面")
            assertEquals(listOf("东码头", "钟楼", "东码头"), versions.map { it.after?.content })
            assertEquals(versions.last().sequence, versions.first().restoredFrom)
            assertEquals(80, versions.first().recordedAt)
            assertEquals("东码头", log.available(chat.messageContext()).single().content)
            val hidden = chat.messages.toMutableList()
            hidden[39] = hidden[39].copy(extensions = hiddenExtension(0))
            assertTrue(log.available(chat.messageContext(hidden)).isEmpty())
        }
    }
}
