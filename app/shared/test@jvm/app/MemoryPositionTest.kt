package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.plugins.MemoryLog
import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.hiddenExtension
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
