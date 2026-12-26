package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.material3.Surface
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.inventory
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.ui.chat.panels.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.*

class SessionMemoryTest {
    private val requests = mutableListOf<List<PromptPart>>()
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            requests.add(parts)
            onSent()
            if (parts.last().text.startsWith("仅分析")) {
                onText("""<lw-plugin id="luminaweave.memory">{"operations":[{"op":"add","content":"在钟楼碰面"}]}</lw-plugin>""")
            } else onText("修订后的东码头记忆 ${requests.size}")
            return null
        }
    }
    private suspend fun sample(): AppState {
        val state = AppState(false, client = client)
        val chat = state.harbor()
        state.chats.add(chat)
        state.open(chat)
        val model = ChatModel("m", "s", "chat", 16384, 512)
        state.configureModel(model.item(""), ChatService("s", "本地", "http://localhost", ""), model)
        state.plugins.installed.add(LongTermMemory.asPackage().copy(enabled = true))
        val host = state.plugins.native
        host.select(chat.id, LongTermMemory.id)
        val a = chat.active
        val log = host.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "周五"), Change(null, null, "海港", "place", mapOf("name" to "东码头")),
            Change(null, null, "我/背包", "item", mapOf("name" to "银钥匙", "owner" to "我"))))
        log.append(a.messages.take(63), listOf(Change(null, null, "海港", "event",
            mapOf("summary" to "归还银钥匙", "place" to "M2"))), evidence = MemorySource(61..62))
        log.append(a.messages.take(110), listOf(Change("M1", "周日"), Change("M3", null, fields = mapOf("owner" to "阿遥")),
            Change(null, "东码头", "我/当前位置")))
        listOf("在码头相约", "阿遥在东码头告白", "会面改到周日").forEachIndexed { i, text ->
            val end = (i + 1) * 40
            a.summaries.add(MemorySummary(i + 1, end + 20, end, null, text, kind = SummaryKind.Stage,
                source = MemorySource((end - 40) until end)))
        }
        a.summaries.add(MemorySummary(4, 140, 80, null, "约好在海边见面。", kind = SummaryKind.Merge, dependencies = listOf(1, 2)))
        return state
    }

    private var frame = 0L
    private fun ImageComposeScene.settle(frames: Int = 32) = repeat(frames) {
        Snapshot.sendApplyNotifications()
        render(frame++ * 16_666_667L).close()
    }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun ImageComposeScene.find(label: String): SemanticsNode? {
        val matches = nodes().filter {
            it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.startsWith(label) } == true
        }
        return matches.lastOrNull { node ->
            node.config[SemanticsProperties.Text].any { it.text == label }
        } ?: matches.lastOrNull()
    }
    private fun ImageComposeScene.click(label: String, frames: Int = 32) {
        val node = assertNotNull(find(label), label)
        assertTrue(assertNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action, label).invoke())
        settle(frames)
    }
    private fun ImageComposeScene.setText(index: Int, value: String) {
        nodes().filter { SemanticsActions.SetText in it.config }[index]
            .config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        settle(5)
    }

    @Test fun overviewAndTabsStayReadOnlyAcrossThemesAndDuringPaging() = runBlocking {
        val state = sample()
        for ((width, dark, theme) in listOf(Triple(320, false, AppearanceSettings()), Triple(360, true, AppearanceSettings()),
            Triple(720, false, AppearanceSettings(seed = 0xff236b58.toInt())))) {
            ImageComposeScene(width, 700) {
                LuminaTheme(dark, theme) { Surface { MemoryPanel(state, {}) } }
            }.use { scene ->
                scene.settle()
                for (label in listOf("概览", "阶段摘要", "长期记忆", "剧情回顾", "近期进展", "此地往事", "背包")) {
                    assertNotNull(scene.find(label), label)
                }
                val start = assertNotNull(scene.find("剧情回顾")).boundsInRoot.left
                scene.click("阶段摘要", frames = 6)
                val middle = assertNotNull(scene.find("剧情回顾")).positionInRoot.x
                assertTrue(middle < start && middle > -width)
                scene.settle()
                assertNotNull(scene.find("会面改到周日"))
                scene.click("长期记忆")
                assertNotNull(scene.find("全部记忆"))
                assertNotNull(scene.find("周日"))
                assertNull(scene.find("周五"))
                scene.click("概览")
                assertEquals(start, assertNotNull(scene.find("剧情回顾")).boundsInRoot.left)
            }
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun messageLinkOpensTheRightStageAndConfirmsThePreviewBeforeRebuilding() = runBlocking {
        val state = sample()
        state.showMemory(63)
        assertEquals(Panel.Memory, state.panel)
        ImageComposeScene(360, 780) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("阶段摘要 · 第 41–80 条"))
            assertNull(scene.find("会面改到周日"))
            scene.click("预览重压")
            assertNotNull(scene.find("重读 · 第 41–80 条"))
            assertNotNull(scene.find("重建 · 阶段概述 · 第 1–80 条"))
            assertNotNull(scene.find("保留 · 阶段摘要 · 第 81–120 条"))
            assertNotNull(scene.find("原文保留 · 第 121–140 条"))
            assertTrue(requests.isEmpty())
            scene.click("确认重压")
            withTimeout(5000) { while (state.current.active.summaries.size < 6) delay(10) }
            scene.settle()
            assertNotNull(scene.find("修订后的东码头记忆 1"))
            assertNotNull(scene.find("旧版"))
            assertEquals(2, requests.size)
        }
    }

    @Test fun manualExtractionConfirmsTheSelectedRangeOnANarrowScreen() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.select(chat.active, 115)
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("立即提取")
            fun fields() = scene.nodes().filter { SemanticsActions.SetText in it.config }
                .map { it.config[SemanticsProperties.EditableText].text }
            assertEquals(listOf("106", "115"), fields())
            scene.setText(0, "109")
            scene.setText(1, "116")
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("开始提取")).config)
            assertTrue(requests.isEmpty())
            scene.setText(1, "111")
            scene.click("开始提取")
            withTimeout(5000) { while (chat.active.extractionStatus?.startsWith("已更新长期记忆") != true) delay(10) }
            scene.settle()
            assertNotNull(scene.find("在钟楼碰面"))
            assertNotNull(scene.find("来源 · 第 109–111 条"))
            assertEquals(listOf("对话 109", "改到周日。", "对话 111"),
                requests.single().filter { it.role != "system" }.map { it.text })
            scene.click("立即提取")
            assertEquals(listOf("112", "115"), fields())
        }
    }

    @Test fun eventSummaryIsVisibleAndEditableOnANarrowScreen() = runBlocking {
        val state = sample()
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("全部记忆")
            scene.click("事件总结")
            val result = assertNotNull(scene.find("经过与结果"))
            assertTrue(result.boundsInRoot.width > 0 && result.positionInRoot.x < 80)
            scene.click("归还银钥匙")
            scene.setText(0, "亲手交还银钥匙")
            scene.click("保存")
            assertNotNull(scene.find("亲手交还银钥匙"))
        }
        val position = state.plugins.native.log(state.current).position(state.current)
        val event = position.eventsAt("M2").single()
        assertEquals("亲手交还银钥匙", event.fact.fields["summary"])
        assertContains(position.directory("海港"), event)
        assertTrue(requests.isEmpty())
    }

    @Test fun editsAtSharedHistoryAndInventoryFollowTheSelectedBranch() = runBlocking {
        val state = sample()
        val chat = state.current
        val (a, b) = chat.branches
        val host = state.plugins.native
        chat.select(a, 20)
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("周五")
            assertNotNull(scene.find("此位置由 2 个分支共用"))
            scene.setText(0, "周六")
            scene.click("保存")
            scene.settle()
            assertNotNull(scene.find("周六"))
        }
        chat.select(a)
        assertEquals("周日", host.log(chat).at(chat.messages).first().content)
        assertTrue(host.inventory(chat)!!.items.isEmpty())
        chat.select(b)
        assertEquals("周六", host.log(chat).at(chat.messages).first().content)
        assertEquals("银钥匙", host.inventory(chat)!!.items.single().name)
        assertTrue(requests.isEmpty())
    }
}
