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
import io.github.kineks0_0.luminaweave.app.plugins.markChecked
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
    private val pauses = mutableMapOf<Int, CompletableDeferred<Unit>>()
    private var failAt = -1
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            requests.add(parts)
            onSent()
            pauses[requests.size]?.await()
            if (requests.size == failAt) throw ChatFailure("连接中断")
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
    private suspend fun ImageComposeScene.awaitLabel(label: String) {
        withTimeout(5000) {
            while (find(label) == null) { delay(10); settle(2) }
        }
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
        val chat = state.current
        val config = state.plugins.native.storage(LongTermMemory.id)
        config.put("timing:${chat.preset.id}", Timing.Summary.name)
        config.put("mode:${chat.preset.id}", OutputMode.Independent.name)
        val log = state.plugins.native.log(chat)
        val entries = log.at(chat.messages)
        chat.draft = "晚点再回"
        pauses[1] = CompletableDeferred()
        pauses[2] = CompletableDeferred()
        state.showMemory(63)
        assertEquals(Panel.Memory, state.panel)
        ImageComposeScene(360, 780) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("阶段摘要 · 第 41–80 条"))
            assertNull(scene.find("会面改到周日"))
            scene.click("重新压缩")
            assertNotNull(scene.find("重读 · 第 41–80 条"))
            assertNotNull(scene.find("重建 · 阶段概述 · 第 1–80 条"))
            assertNotNull(scene.find("沿用 · 阶段摘要 · 第 1–40 条"))
            assertNotNull(scene.find("保留 · 阶段摘要 · 第 81–120 条"))
            assertNotNull(scene.find("原文保留 · 第 121–140 条"))
            assertTrue(requests.isEmpty())
            scene.click("确认重压")
            scene.awaitLabel("1/2 · 正在重读第 41–80 条")
            pauses.getValue(1).complete(Unit)
            scene.awaitLabel("2/2 · 正在重建阶段概述 · 第 1–80 条")
            assertEquals(listOf(4, 3), chat.memory.history().selected.map { it.version })
            pauses.getValue(2).complete(Unit)
            scene.awaitLabel("已更新 2 份摘要")
            scene.settle()
            assertNotNull(scene.find("修订后的东码头记忆 1"))
            assertNotNull(scene.find("首次覆盖 · 阶段摘要 · 第 41–80 条 · 版本 2"))
            assertNotNull(scene.find("旧版"))
            scene.click("查看旧版")
            assertNotNull(scene.find("阿遥在东码头告白"))
            assertNotNull(scene.find("约好在海边见面。"))
            assertEquals(entries, log.at(chat.messages))
            assertEquals("晚点再回", chat.draft)
            assertEquals(2, requests.size)
        }
        ImageComposeScene(360, 780) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("旧版")
            scene.click("查看来源")
            assertNotNull(scene.find("版本 2 · 第 100 条后生效 · 旧版"))
            assertNotNull(scene.find("第 63 条 ·"))
            assertEquals(2, requests.size)
        }
    }

    @Test fun previewExplainsTheDependencyAndSwitchesScopeWithoutCallingTheModel() = runBlocking {
        val state = sample()
        val branch = state.current.active
        branch.summaries.add(branch.summaries[2].copy(version = 5, dependencies = listOf(4)))
        branch.summaries[1] = branch.summaries[1].copy(manual = true)
        state.showMemory(summary = branch.summaries[1])
        ImageComposeScene(320, 640) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("重读 · 第 41–80 条"))
            assertNotNull(scene.find("重读 · 第 81–120 条"))
            assertNotNull(scene.find("引用了第 1–80 条的概述"))
            assertNotNull(scene.find("手动补充的内容可能丢失"))
            scene.click("全部已压缩内容")
            assertNotNull(scene.find("重读 · 第 1–40 条"))
            assertNotNull(scene.find("原文保留 · 第 121–140 条"))
            assertNull(scene.find("沿用 · 阶段摘要"))
            scene.click("受影响部分")
            assertNull(scene.find("重读 · 第 1–40 条"))
            scene.click("取消")
            assertNull(scene.find("确认重压"))
        }
        assertTrue(requests.isEmpty())
        assertEquals(5, branch.summaries.size)
    }

    @Test fun choosingOnlyTheMergeUsesItsStagesAndLeavesTheRawMessagesAlone() = runBlocking {
        val state = sample()
        val chat = state.current
        val branch = chat.active
        state.showMemory(summary = branch.summaries.last())
        ImageComposeScene(320, 680) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("沿用已有阶段摘要"))
            assertNull(scene.find("重读 ·"))
            assertTrue(requests.isEmpty())
            scene.click("确认重压")
            scene.awaitLabel("已更新 1 份摘要")
            assertEquals(listOf(1, 2), branch.summaries.last().dependencies)
            assertEquals(listOf(5, 3), chat.memory.history().selected.map { it.version })
        }
        val parts = requests.single()
        assertTrue(parts.any { "阿遥在东码头告白" in it.text })
        assertTrue(parts.none { "银钥匙还给" in it.text })
    }

    @Test fun changedPreviewRequiresRefreshAndStoppingOrFailingKeepsBothVersions() = runBlocking {
        val state = sample()
        val chat = state.current
        val branch = chat.active
        val before = branch.summaries.toList()
        state.showMemory(63)
        pauses[2] = CompletableDeferred()
        ImageComposeScene(360, 760) {
            LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("重新压缩")
            assertTrue(chat.editMessage(branch.messages[62], "改在钟楼见面"))
            scene.settle()
            assertNotNull(scene.find("原文或摘要已变化"))
            assertNull(scene.find("确认重压")?.config?.getOrNull(SemanticsActions.OnClick))
            scene.click("刷新范围")
            assertTrue(requests.isEmpty())
            scene.click("确认重压")
            scene.awaitLabel("2/2 · 正在重建")
            withTimeout(5000) { while (requests.size < 2) delay(10) }
            assertTrue(requests.first().any { "改在钟楼见面" in it.text })
            scene.click("停止")
            scene.awaitLabel("已取消重压，原摘要未变")
            assertEquals(before, branch.summaries.toList())
            failAt = 4
            scene.click("重新压缩")
            scene.click("确认重压")
            scene.awaitLabel("重压失败，原摘要未变。连接中断")
            assertNull(scene.find("查看旧版"))
        }
        assertEquals(before, branch.summaries.toList())
        assertEquals(4, requests.size)
    }

    @Test fun messageSourcesOpenAtTheOriginalWithoutMovingTheChat() = runBlocking {
        val state = sample()
        val chat = state.current
        val branch = chat.active
        chat.draft = "等我回来"
        val visits = chat.branches.map { it.visited }
        state.showMemory(63)
        ImageComposeScene(320, 760) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("当前生效"))
            assertNotNull(scene.find("首次覆盖"))
            scene.click("查看原文")
            assertNotNull(scene.find("第 63 条原文"))
            assertNotNull(scene.find(chat.messages[62].text))
        }
        branch.messages[62] = branch.messages[62].copy(text = "阿遥接过了银钥匙。", contentRevision = 1)
        ImageComposeScene(360, 760) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            val firstSource = scene.nodes().first { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "查看来源" } == true
            }
            firstSource.config[SemanticsActions.OnClick].action!!()
            scene.settle()
            assertNotNull(scene.find("组成阶段"))
            scene.click("阶段摘要 · 第 41–80 条")
            val row = assertNotNull(scene.find("第 63 条 ·"))
            assertTrue(row.boundsInRoot.height > 0)
            assertTrue(row.config[SemanticsProperties.Text].any { "原文已修改" in it.text })
            assertNotNull(scene.find(chat.messages[62].text))
        }
        assertSame(branch, chat.active)
        assertFalse(chat.inHistory)
        assertEquals("等我回来", chat.draft)
        assertEquals(visits, chat.branches.map { it.visited })
        assertTrue(requests.isEmpty())
    }

    @Test fun legacySourcesKeepTheirBaseVersionsAndShowCurrentText() = runBlocking {
        val state = sample()
        val chat = state.current
        val branch = chat.active
        branch.summaries.clear()
        for (i in 1..3) branch.summaries.add(MemorySummary(i, 140, i * 40, (i - 1).takeIf { it > 0 }, "旧摘要$i"))
        branch.summaries.add(branch.summaries[1].copy(version = 4, text = "新版东码头"))
        val history = chat.memory.history()
        ImageComposeScene(320, 600) {
            LuminaTheme(true) { SummarySources(history, branch.summaries[2], 62) {} }
        }.use { scene ->
            scene.settle()
            scene.click("记忆摘要 · 第 1–80 条")
            assertNotNull(scene.find("版本 2 · 第 140 条后生效 · 旧版"))
            assertNotNull(scene.find("旧摘要 · 展示当前原文"))
            assertNotNull(scene.find("第 63 条 ·"))
            assertNull(scene.find("新版东码头"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun skippedInactiveAndUncompressedMessagesHaveDistinctStates() = runBlocking {
        val state = sample()
        val chat = state.current
        val branch = chat.active
        branch.messages[62] = branch.messages[62].copy(hiddenExtension(0))
        branch.summaries[1] = branch.summaries[1].copy(source = chat.messageContext().source(40..79))
        branch.summaries[2] = branch.summaries[2].copy(stale = true)
        state.showMemory(63)
        ImageComposeScene(360, 720) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("消息已隐藏，压缩时跳过"))
            assertNull(scene.find("首次覆盖"))
            scene.setText(0, "110")
            assertNotNull(scene.find("关联摘要已停用"))
            scene.setText(0, "132")
            assertNotNull(scene.find("尚未压缩"))
            assertNull(scene.find("查看来源"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun historyDoesNotExposeLaterStagesAndMissingSourcesAreNotUncompressed() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.select(chat.active, 90)
        state.showMemory(63)
        ImageComposeScene(360, 740) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("尚未压缩"))
            assertNull(scene.find("阶段摘要 · 第 41–80 条"))
            chat.active.summaries.add(MemorySummary(5, 90, 80, 99, "旧摘要"))
            scene.settle()
            assertNotNull(scene.find("来源无法确认"))
            assertNull(scene.find("尚未压缩"))
            assertNull(scene.find("重新压缩"))
        }
        assertEquals(90, chat.historyPosition)
        assertTrue(requests.isEmpty())
    }

    @Test fun shortHistoryOffersManualCompressionWithoutSendingOnPreview() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.select(chat.active, 8)
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("阶段摘要")
            scene.awaitLabel("暂无需压缩")
            assertNull(scene.find("压缩记忆"))
            scene.click("调整范围")
            scene.click("全部压缩")
            assertNotNull(scene.find("压缩 7 条"))
            assertTrue(requests.isEmpty())
            scene.click("压缩记忆")
            withTimeout(5000) { while (chat.summary == null) delay(10) }
            assertEquals(7, chat.summary?.covered)
        }
    }

    @Test fun updateCountsOnlyPendingMessagesInsideTheSelectedWindow() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.select(chat.active, 120)
        val storage = state.plugins.native.storage(LongTermMemory.id, chat.id)
        for (range in listOf(0..19, 48..93, 102..115)) storage.markChecked(chat.messages, range)
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.awaitLabel("40 条待整理")
            scene.click("调整范围")
            assertNotNull(scene.find("12 条待整理"))
            scene.click("最近 10 条消息")
            assertNotNull(scene.find("4 条待整理"))
            assertTrue(requests.isEmpty())
            scene.click("更新长期记忆")
            scene.awaitLabel("36 条待整理")
            assertNotNull(scene.find("来源 · 第 117–120 条"))
            scene.click("更新长期记忆")
            scene.awaitLabel("暂无待整理消息")
            assertNull(scene.find("调整范围"))
            assertEquals(listOf(116..119, 20..47, 94..101).map { range -> range.map { chat.messages[it].text } },
                requests.map { parts -> parts.filter { it.role != "system" }.map { it.text } })
        }
    }

    @Test fun rebuildingRequiresConfirmationAndCanBeRestoredWithoutARequest() = runBlocking {
        val state = sample()
        val chat = state.current
        val host = state.plugins.native
        host.storage(LongTermMemory.id, chat.id).markChecked(chat.messages, chat.messages.indices)
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            fun menu() {
                val button = scene.nodes().first {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("长期记忆更多操作") == true
                }
                button.config[SemanticsActions.OnClick].action!!.invoke()
                scene.settle()
            }
            scene.settle()
            scene.click("长期记忆")
            scene.awaitLabel("暂无待整理消息")
            menu()
            scene.click("重建长期记忆")
            assertTrue(requests.isEmpty())
            scene.click("确认重建")
            withTimeout(5000) { while (chat.active.previousMemoryVersion == null) delay(10) }
            scene.settle()
            assertNotNull(scene.find("在钟楼碰面"))
            assertNull(scene.find("周日"))
            menu()
            scene.click("恢复上一版")
            scene.click("确认恢复")
            withTimeout(5000) { while (chat.active.previousMemoryVersion != null) delay(10) }
            scene.settle()
            assertNotNull(scene.find("周日"))
            assertNull(scene.find("在钟楼碰面"))
            assertEquals(1, requests.size)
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
