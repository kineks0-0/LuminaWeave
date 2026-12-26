package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.harbor
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class BranchMemoryTest {
    @Test
    fun onlySummariesInUseAtEachReadingPositionAreCompared() {
        val state = AppState(false)
        val chat = state.harbor()
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        val first = MemorySummary(1, 60, 40, null, "初次相约", source = MemorySource(0..39), kind = SummaryKind.Stage)
        val second = MemorySummary(2, 100, 80, null, "归还钥匙", source = MemorySource(40..79), kind = SummaryKind.Stage)
        val merged = MemorySummary(3, 120, 80, null, "相约并还钥匙", kind = SummaryKind.Merge, dependencies = listOf(1, 2))
        val ending = MemorySummary(4, 140, 120, null, "周日", source = MemorySource(80..119), kind = SummaryKind.Stage)
        a.summaries.addAll(listOf(first, second, merged, ending,
            MemorySummary(5, 140, 140, null, "仅供回顾", kind = SummaryKind.Overview)))
        b.summaries.addAll(listOf(first, second, merged, ending.copy(text = "周五"),
            MemorySummary(5, 140, 130, null, "已失效", stale = true)))
        chat.select(a, 90)
        fun summaries() = BranchMemory(chat, log, a, chat.messages.size, b).summaries
        assertEquals(listOf("初次相约"), summaries().mapNotNull { it.current?.text })
        assertEquals(listOf("相约并还钥匙", "周五"), summaries().mapNotNull { it.other?.text })
        chat.select(a, 100)
        assertEquals(listOf("初次相约", "归还钥匙"), summaries().mapNotNull { it.current?.text })
        chat.select(a)
        val rows = summaries()
        assertEquals(2, rows.size)
        assertEquals("相约并还钥匙", rows.first().shared?.text)
        assertEquals(ending.label, rows.last().label)
        assertNull(rows.last().shared)
        assertEquals("周日", rows.last().current?.text)
        assertEquals("周五", rows.last().other?.text)
    }

    @Test
    fun sameIdTracksChangesAndIdenticalNamesStaySeparate() = runBlocking {
        val state = AppState(false)
        val chat = state.harbor()
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "周五", "约定"), Change(null, "银钥匙")))
        log.append(a.messages.take(110), listOf(Change("M1", "周日"), Change("M2", null)))
        val watch = Change(null, "怀表", "我/背包")
        log.append(a.messages, listOf(watch))
        log.append(b.messages, listOf(watch))
        chat.select(a, 90)
        val past = BranchMemory(chat, log, a, chat.messages.size, b).facts
        assertEquals(2, past.count { it.current == it.other })
        assertNull(past.last().current)
        chat.select(a)
        val rows = BranchMemory(chat, log, a, chat.messages.size, b).facts
        assertEquals(4, rows.size)
        assertEquals("周日", rows.first().current?.text)
        assertEquals("周五", rows.first().other?.text)
        assertNull(rows.single { it.other?.text == "银钥匙" }.current)
        assertNull(rows.single { it.current?.text == "怀表" }.other)
        assertNull(rows.single { it.other?.text == "怀表" }.current)
    }

    @Test
    fun eachSideResolvesItsOwnPlaceNamesAndPaths() = runBlocking {
        val state = AppState(false)
        val chat = state.harbor()
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        log.append(a.messages.take(64), listOf(
            Change(null, null, table = "place", fields = mapOf("name" to "东码头")),
            Change(null, "归还钥匙", table = "event", fields = mapOf("place" to "东码头")),
            Change(null, "带上航图", "行前")
        ))
        log.append(b.messages, listOf(Change("M1", null, fields = mapOf("name" to "旧渡口")),
            Change("M3", null, path = "航行")))
        val rows = BranchMemory(chat, log, a, chat.messages.size, b).facts
        val event = rows.single { it.label == "事件总结" }
        assertEquals("场所 东码头 · 归还钥匙", event.current?.text)
        assertEquals("场所 旧渡口 · 归还钥匙", event.other?.text)
        val note = rows.single { it.current?.text == "带上航图" }
        assertNull(note.shared)
        assertNull(note.label)
        assertEquals("行前", note.current?.label)
        assertEquals("航行", note.other?.label)
    }
}
