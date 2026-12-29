package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.sdk.Change
import java.io.ByteArrayOutputStream
import kotlin.test.*
import kotlinx.coroutines.runBlocking

internal fun AppState.harbor(): Conversation {
    fun row(n: Int, id: Int = n, parent: Int = id - 1) = ChatMessage(id, parent, n % 2 == 0, when (n) {
        20 -> "周五见。"
        40 -> "明天到东码头来好吗？"
        41 -> "好，我会去的。"
        62 -> "你还带着银钥匙吗？"
        63 -> "在东码头把银钥匙还给了阿遥。<状态>仅展示</状态>\n```openui-lang\nroot = Text(\"已归还\")\n```\n<UpdateVariable>_.set('keys',0)</UpdateVariable>"
        64 -> "收到了，谢谢。"
        110 -> if (id == n) "改到周日。" else "还是周五。"
        else -> "对话 $n"
    })
    val shared = (1..100).map { row(it) }
    val a = Branch(1, shared + (101..140).map { row(it) })
    val b = Branch(2, shared + (101..140).map { row(it, it + 40, if (it == 101) 100 else it + 39) })
    return createChat(Role.Assistant, "东码头", "", listOf(a, b))
}

class MemoryPositionTest {
    @Test fun namedFactsUpdateByFullPathEvenWhenNotRecalled() = runBlocking {
        val chat = AppState(false).harbor()
        val (a, b) = chat.branches
        val log = MemoryLog(chat.id, null)
        val path = "我/约定"
        log.append(a.messages.take(20), listOf(
            Change(null, "周五", "/$path/"), Change(null, "周六", path), Change(null, "东码头", "$path/地点"),
            Change(null, "展票", path, "item"), Change(null, "车票", path, "item"),
            Change(null, "未分类一"), Change(null, "未分类二", "")
        ))
        val shared = log.at(b.messages)
        assertEquals(listOf("周六", "东码头", "展票", "车票", "未分类一", "未分类二"), shared.map { it.content })
        log.append(a.messages.take(110), listOf(Change(null, "周日", path)), expected = emptyList(), evidence = MemorySource(109..109))
        val updated = log.position(chat, a).entries.last()
        assertEquals("M1", updated.fact.id)
        assertEquals("周日", updated.fact.content)
        assertEquals(109..109, updated.source?.range)
        assertEquals(shared.drop(1), log.at(a.messages).dropLast(1))
        assertEquals(shared, log.at(b.messages))
        log.append(a.messages, listOf(Change(null, "过期", path)), expected = shared)
        assertEquals("周日", log.at(a.messages).last().content)
        log.append(b.messages, listOf(Change("M1", null, "新约定")))
        log.append(b.messages, listOf(Change(null, "过期", path), Change(null, "过期", "新约定")), expected = shared)
        assertEquals("周六", log.at(b.messages).single { it.path == "新约定" }.content)
        assertEquals(shared.size, log.at(b.messages).size)
    }

    @Test fun movingOntoAnOccupiedPathUpdatesTheDestinationAndReleasesTheSource() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五", "约定"), Change(null, "周六", "改期")))
        log.append(path.take(40), listOf(Change("M2", null, "约定"), Change(null, "周日", "改期")))
        assertEquals(listOf("周六", "周日"), log.at(path).map { it.content })
        assertEquals("M1", log.at(path).first().id)
        log.append(path, listOf(Change("M1", null), Change(null, "周一", "约定")))
        assertEquals("周一", log.at(path).single { it.path == "约定" }.content)
        assertEquals("周五", log.at(path.take(20)).first().content)
    }

    @Test fun historicalMergeKeepsLaterEditsAndForgetsOnTheirOwnBranch() = withEmptyDatabase { file ->
        val store = ChatStore(file)
        val state = AppState(false, store)
        try {
            state.restore()
            val chat = state.harbor()
            store.insert(listOf(chat))
            val (a, b) = chat.branches
            val log = state.plugins.native.log(chat)
            log.append(a.messages.take(20), listOf(Change(null, "旧安排", "日程"), Change(null, "周五", "约定")))
            log.append(a.messages.take(110), listOf(Change("M2", "周日", "约定")))
            log.append(b.messages.take(110), listOf(Change("M2", "周六")))
            log.append(b.messages.take(120), listOf(Change("M2", null)))
            log.append(a.messages.take(50), listOf(Change("M2", null, "日程")))
            val shared = log.at(a.messages.take(50)).single()
            assertEquals("M1", shared.id)
            assertEquals("周五", shared.content)
            assertEquals("周日", log.at(a.messages).single().content)
            assertEquals("周六", log.at(b.messages.take(110)).single().content)
            assertTrue(log.at(b.messages).isEmpty())
        } finally { store.closeAfter(state) }
        reopen(file) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            val (a, b) = chat.branches
            val log = app.plugins.native.log(chat)
            val history = log.history(log.position(chat, b))
            assertEquals(listOf("周六", "周五", "旧安排"), history.versions("日程").map { it.after?.content })
            assertEquals("遗忘", history.revisions.last().action)
            assertEquals("M1", history.revisions.last().before?.id)
            assertTrue(log.at(b.messages).isEmpty())
            assertEquals(mapOf("日程" to "周日"), log.at(a.messages).associate { it.path to it.content })
        }
    }

    @Test fun aLaterAddToTheOldPathDoesNotTakeBackAMovedFact() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "看展", "约定")))
        log.append(path.take(110), listOf(Change(null, "聚餐", "约定")))
        log.append(path.take(120), listOf(Change("M1", "周五聚餐")))
        log.append(path.take(50), listOf(Change("M1", null, "约定/看展")))
        val facts = log.at(path.take(110))
        assertEquals(mapOf("约定/看展" to "看展", "约定" to "聚餐"), facts.associate { it.path to it.content })
        assertEquals(2, facts.map { it.id }.distinct().size)
        log.append(path, listOf(Change("M1", "看画展")))
        assertEquals("看画展", log.at(path).single { it.path == "约定/看展" }.content)
        assertEquals("周五聚餐", log.at(path).single { it.path == "约定" }.content)
    }

    @Test fun oldDuplicatePathsFollowReplayOrderAndStayForgotten() = runBlocking {
        val chat = AppState(false).harbor()
        val data = """{"path":"我/约定"}"""
        val log = MemoryLog(chat.id, null, listOf(
            MemoryRow(chat.id, 1, 20, 0, "M1", "周五", 0, data),
            MemoryRow(chat.id, 2, 40, 0, "M2", "周六", 0, data),
            MemoryRow(chat.id, 3, 60, 0, "M1", "周日", 0)
        ))
        val path = chat.messages
        assertEquals("周五", log.at(path.take(20)).single().content)
        assertEquals("周六", log.at(path.take(40)).single().content)
        assertEquals("周日", log.at(path).single().content)
        log.append(path, listOf(Change("M1", null)))
        assertTrue(log.at(path).isEmpty())
        assertEquals("周六", log.at(path.take(40)).single().content)
        assertTrue(log.at(path).isEmpty())
    }

    @Test fun movingOnlyTheDirectoryKeepsTheSourceWhenReplacingAnotherFact() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五", "约定")))
        log.append(path.take(41), listOf(Change(null, "东码头见", "新约定")), evidence = MemorySource(39..40))
        log.append(path.take(64), listOf(Change("M2", null, "约定")))
        val hidden = path.toMutableList()
        hidden[39] = hidden[39].copy(extensions = hiddenExtension(0))
        assertTrue(log.available(chat.messageContext(hidden)).isEmpty())
        log.append(path.take(50), listOf(Change("M2", "钟楼见")))
        assertEquals("钟楼见", log.at(path).single().content)
        log.append(path.take(55), listOf(Change("M2", null)))
        assertEquals("周五", log.at(path).single().content)
    }

    @Test fun historicalCorrectionsFollowOnlyThePathInView() = runBlocking {
        val state = AppState(false)
        val chat = state.harbor()
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "周五")))
        log.append(a.messages.take(110), listOf(Change("M1", "周日")))
        chat.select(a, 20)
        val shared = log.position(chat)
        assertEquals(2, shared.references)
        assertEquals("周五", shared.entries.single().fact.content)
        log.append(shared.path, listOf(Change("M1", "周六")))
        assertTrue(log.position(chat, a, 19).entries.isEmpty())
        assertEquals("周日", log.position(chat, a, 140).entries.single().fact.content)
        assertEquals("周六", log.position(chat, b, 140).entries.single().fact.content)
        chat.select(a, 125)
        assertEquals(1, log.position(chat).references)
        log.append(chat.messages, listOf(Change("M1", null)))
        assertTrue(log.position(chat, a, 140).entries.isEmpty())
        assertEquals("周六", log.position(chat, b, 140).entries.single().fact.content)
        val other = state.harbor()
        assertTrue(state.plugins.native.log(other).position(other).entries.isEmpty())
        assertTrue(state.plugins.native.log(other).position(other).summaries.isEmpty())
    }

    @Test fun laterPathWritesSurviveEditingTheFirstSourceAndRestart() = withEmptyDatabase { file ->
        val store = ChatStore(file)
        val state = AppState(false, store)
        try {
            state.restore()
            val chat = state.harbor()
            store.insert(listOf(chat))
            val log = state.plugins.native.log(chat)
            log.append(chat.messages.take(20), listOf(Change(null, "周五", "约定")))
            log.append(chat.messages.take(110), listOf(Change(null, "周日", "约定")))
            assertTrue(chat.editMessage(chat.messages[19], "到时再约。"))
            assertTrue(log.at(chat.messages.take(100)).isEmpty())
            assertEquals("周日", log.at(chat.messages).single().content)
            log.append(chat.messages.take(120), listOf(Change(null, "周六", "改期")))
            val source = log.at(chat.messages).single { it.path == "改期" }
            log.append(chat.messages, listOf(Change(source.id, null, "约定")))
        } finally {
            store.closeAfter(state)
        }
        reopen(file) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            val log = app.plugins.native.log(chat)
            val latest = log.at(chat.messages).single()
            assertEquals("M1", latest.id)
            assertEquals("周六", latest.content)
            assertTrue(log.at(chat.branches.last().messages).isEmpty())
        }
    }

    @Test fun aLateExtractionDoesNotUndoAnEditOrForget() = runBlocking {
        val chat = AppState(false).harbor()
        val log = MemoryLog(chat.id, null)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五"), Change(null, "待归还")))
        val pending = log.at(path)
        log.append(path.take(41), listOf(Change("M1", "周六"), Change("M2", null)))
        log.append(path.take(64), listOf(Change("M1", null), Change("M2", "已归还")),
            evidence = MemorySource(61..63), expected = pending)
        assertEquals(listOf("周六"), log.at(path).map { it.content })
        log.append(path.take(110), listOf(Change("M1", "周日")), evidence = MemorySource(109..109), expected = log.at(path))
        assertEquals("周日", log.at(path).single().content)
    }

    @Test fun filteredEvidenceStaysLocalAndReappearsWhenTheRuleIsRestored() = runBlocking {
        val state = AppState(false)
        val chat = state.harbor()
        val log = state.plugins.native.log(chat)
        val path = chat.messages.take(80)
        val evidence = chat.messageContext(path).source(61..63)
        log.append(path, listOf(Change(null, "银钥匙 · 仅展示")), evidence = evidence)
        chat.active.summaries.add(MemorySummary(1, 80, 80, null, "仅展示", source = evidence))
        val rule = RegexScript(find = "<状态>.*?</状态>", promptOnly = true)
        state.library.globalScripts = listOf(rule.copy(markdownOnly = true, promptOnly = false))
        assertEquals(1, log.available(chat.messageContext()).size)
        assertNotNull(chat.summary)
        state.library.globalScripts = listOf(rule)
        assertNull(chat.summary)
        assertTrue(log.available(chat.messageContext()).isEmpty())
        assertEquals(1, log.position(chat).entries.size)
        assertTrue(chat.promptPlan(input = "后来呢").compose().parts.none { "仅展示" in it.text })
        state.library.globalScripts = emptyList()
        assertEquals(1, log.available(chat.messageContext()).size)
        val hidden = path.toMutableList()
        hidden[62] = hidden[62].copy(extensions = hiddenExtension(0))
        assertTrue(log.available(chat.messageContext(hidden)).isEmpty())
    }

    @Test fun upgradeRestartAndSingleChatRestoreKeepBothBranchesAndSources() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        try {
            state.restore()
            val chat = state.harbor()
            store.insert(listOf(chat))
            val log = state.plugins.native.log(chat)
            assertTrue(log.append(chat.messages.take(20), listOf(Change(null, "周五"))))
            assertTrue(log.append(chat.messages.take(110), listOf(Change("M1", "周日"))))
            assertTrue(store.saveSummary(chat.id, 1, MemorySummary(1, 100, 80, null, "累计摘要")))
        } finally {
            store.closeAfter(state)
        }
        BundledSQLiteDriver().open(path).use {
            it.execSQL("ALTER TABLE branch DROP COLUMN memoryVersion")
            it.execSQL("ALTER TABLE branch DROP COLUMN previousMemoryVersion")
            it.execSQL("ALTER TABLE memory_operation DROP COLUMN memoryVersion")
            it.execSQL("ALTER TABLE memory_operation DROP COLUMN details")
            it.execSQL("ALTER TABLE chat_summary DROP COLUMN details")
            it.execSQL("PRAGMA user_version = 25")
        }
        val output = ByteArrayOutputStream()
        reopen(path) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            val log = app.plugins.native.log(chat)
            assertEquals("记录于第 20 条", log.position(chat, chat.branches.last(), 140).entries.single().origin)
            assertEquals(80, chat.summary?.covered)
            log.append(chat.messages.take(80), listOf(Change(null, "归还银钥匙")), evidence = MemorySource(61..63))
            val selection = mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title))
            assertTrue(app.exportData(selection, output, singleChat = true))
        }
        val backup = DataBackup { output.toByteArray().inputStream() }
        reopen("$path.copy") { assertTrue(it.importData(backup, backup.options, singleChat = true)) }
        for (name in listOf(path, "$path.copy")) reopen(name) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            val (a, b) = chat.branches
            val log = app.plugins.native.log(chat)
            assertEquals("周日", log.at(a.messages).first().content)
            assertEquals("周五", log.at(b.messages).first().content)
            assertEquals(61..63, log.position(chat, b, 140).entries.last().source?.range)
            assertEquals(80, chat.summary?.covered)
        }
    }
}
