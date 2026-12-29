package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.plugin.asPackage
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.ui.chat.panels.memory.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.components.SheetPages
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class PlaceEventsTest {
    private fun event(summary: String, place: String = "东码头") = Change(null, null, table = "event",
        fields = mapOf("place" to place, "summary" to summary, "people" to "阿遥", "time" to "傍晚"))

    private suspend fun harborEvents(): AppState {
        val state = AppState(false)
        val chat = state.harbor()
        state.chats.add(chat)
        state.open(chat)
        state.plugins.installed.add(LongTermMemory.asPackage().copy(enabled = true))
        val host = state.plugins.native
        host.select(chat.id, LongTermMemory.id)
        val log = host.log(chat)
        val (a, b) = chat.branches
        log.append(a.messages.take(20), listOf(
            Change(null, null, table = "place", fields = mapOf("name" to "东码头")),
            Change(null, null, table = "place", fields = mapOf("name" to "钟楼")),
            Change(null, "东码头", "我/当前位置")))
        log.append(a.messages.take(63), listOf(event("交还钥匙")), evidence = MemorySource(60..62, mapOf(60 to "")))
        log.append(a.messages.take(80), listOf(event("挥手送别"), event("钟楼响起", "钟楼")), evidence = MemorySource(79..79))
        log.append(a.messages.take(102), listOf(event("重返码头")))
        log.append(a.messages.take(110), listOf(Change("M4", null, fields = mapOf("summary" to "归还银钥匙"))))
        log.append(b.messages.take(102), listOf(event("乘船离开")))
        a.summaries.add(MemorySummary(1, 90, 80, null, "阿遥在东码头告白", kind = SummaryKind.Stage,
            source = MemorySource(40..79)))
        return state
    }

    @Test fun correctionRetainsStoryOrderOnItsOwnPath() = runBlocking {
        val state = harborEvents()
        val chat = state.current
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        fun events() = log.position(chat).eventsAt("M1").map { it.fact.fields["summary"] }
        assertEquals(listOf("归还银钥匙", "挥手送别", "重返码头"), events())
        log.append(a.messages.take(120), listOf(Change("M4", null, fields = mapOf("people" to "我和阿遥"))),
            evidence = MemorySource(118..119))
        assertEquals(listOf(60..62, 118..119), log.position(chat).eventsAt("M1").first().eventSources.map { it.range })
        chat.select(a, 75)
        assertEquals(listOf("交还钥匙"), events())
        chat.select(b)
        assertEquals(listOf("交还钥匙", "挥手送别", "乘船离开"), events())
    }

    private var frame = 0L
    private fun ImageComposeScene.settle() = repeat(32) {
        Snapshot.sendApplyNotifications()
        render(frame++ * 16_666_667L).close()
    }

    private fun ImageComposeScene.find(label: String) = semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.startsWith(label) } == true }

    private fun ImageComposeScene.click(label: String) {
        val node = assertNotNull(find(label), label)
        assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun eventSheet(state: AppState, verify: ImageComposeScene.() -> Unit) {
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
        ImageComposeScene(320, 700) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false, AppearanceSettings()) { Surface { SheetPages { MemoryPanel(state, {}) } } }
            }
        }.use { scene ->
            scene.settle()
            scene.click("此地往事")
            scene.verify()
        }
    }

    @Test fun onlyKnownSourcesExpandAndReadingLeavesTheChatUntouched() = runBlocking {
        val state = harborEvents()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        chat.active.messages[61] = chat.messages[61].copy(text = "银钥匙还在你那儿吗？", contentRevision = 1)
        val before = log.position(chat)
        chat.draft = "先问问阿遥"
        eventSheet(state) {
            assertNull(find("阿遥在东码头告白"))
            assertNull(find("钟楼响起"))
            assertNull(find("乘船离开"))
            assertNotNull(find("提取范围 · 第 61–63 条"))
            assertNotNull(find("来源 · 第 80 条"))
            assertNotNull(find("记录于第 102 条"))
            assertFalse(SemanticsActions.OnClick in assertNotNull(find("重返码头")).config)
            assertNull(find("银钥匙还在你那儿吗？"))
            click("归还银钥匙")
            assertNull(find("对话 61"))
            assertNotNull(find("银钥匙还在你那儿吗？"))
            assertTrue(assertNotNull(find("第 62 条 ·")).config[SemanticsProperties.Text].any { "原文已修改" in it.text })
            assertNotNull(find("在东码头把银钥匙还给了阿遥"))
            assertNotNull(find("阶段摘要 · 第 41–80 条"))
            assertNull(find("阿遥在东码头告白"))
            click("挥手送别")
            assertNotNull(find("对话 80"))
            click("归还银钥匙")
            assertNull(find("银钥匙还在你那儿吗？"))
            assertNotNull(find("对话 80"))
            click("阶段摘要 · 第 41–80 条")
            assertNotNull(find("阿遥在东码头告白"))
        }
        assertEquals(before, log.position(chat))
        assertEquals("先问问阿遥", chat.draft)
        assertFalse(chat.inHistory)
    }

    @Test fun skippedMessagesCannotMoveAnEventEarlierOrOpenAnEmptySource() = runBlocking {
        val state = harborEvents()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        log.append(chat.messages.take(103), listOf(event("登船")),
            evidence = MemorySource(100..102, mapOf(100 to "", 101 to "")))
        log.append(chat.messages.take(104), listOf(event("起航")), evidence = MemorySource(103..103, mapOf(103 to "")))
        val events = log.position(chat).eventsAt("M1")
        assertEquals(listOf("重返码头", "登船", "起航"), events.takeLast(3).map { it.fact.fields["summary"] })
        eventSheet(state) {
            assertNotNull(find("提取范围 · 第 101–103 条"))
            assertNotNull(find("记录于第 104 条"))
            assertFalse(SemanticsActions.OnClick in assertNotNull(find("起航")).config)
        }
    }

    @Test fun longBatchesRevealMoreOnDemandAndJumpToTheFirstIncludedMessage() = runBlocking {
        val state = harborEvents()
        val chat = state.current
        state.plugins.native.log(chat).append(chat.messages.take(132), listOf(event("等待潮汐")),
            evidence = MemorySource(119..131, mapOf(119 to "")))
        eventSheet(state) {
            click("等待潮汐")
            assertNull(find("对话 120"))
            assertNotNull(find("对话 130"))
            assertNull(find("对话 131"))
            click("继续查看原文（剩余 2 条）")
            assertNotNull(find("对话 132"))
            assertFalse(chat.inHistory)
            click("回看起点")
        }
        assertEquals(121, chat.historyPosition)
    }
}
