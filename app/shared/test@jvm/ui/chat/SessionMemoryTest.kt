package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.app.plugins.memory.markChecked
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.sdk.MemoryColumn
import io.github.kineks0_0.luminaweave.ui.chat.components.SummarySources
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.memory.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.components.SheetPages
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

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
        return matches.lastOrNull { it.config[SemanticsProperties.Text].first().text == label }
            ?: matches.lastOrNull { node -> node.config[SemanticsProperties.Text].any { it.text == label } }
            ?: nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            ?: matches.lastOrNull()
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

    private fun ImageComposeScene.fill(label: String, value: String) {
        val field = nodes().single { node ->
            SemanticsActions.SetText in node.config &&
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }
        assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
        settle(5)
    }

    @Test fun inventoryOpensFromOptionsAndOverviewAtTheReadingPosition() = runBlocking {
        val state = sample()
        val chat = state.current
        val (a, b) = chat.branches
        val host = state.plugins.native
        val log = host.log(chat)
        val before = log.position(chat)
        chat.draft = "等等，我还有话要说"
        b.draft = "明早再来"
        b.draftData = """{"when":"tomorrow"}"""
        state.panel = Panel.Options
        chat.select(a, 19)
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { ChatPanel(state, state.panel) { state.panel = it } }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("会话选项"))
            assertNull(scene.find("背包"))
            chat.select(a, 109)
            scene.settle()
            val entry = assertNotNull(scene.find("背包")).boundsInRoot
            assertTrue(entry.height >= 48 && entry.left >= 0 && entry.right <= 320)
            scene.click("背包")
            assertEquals(Panel.Inventory, state.panel)
            assertFalse(SemanticsActions.OnClick in assertNotNull(scene.find("银钥匙")).config)
            assertNull(scene.find("填入草稿"))
            assertNull(scene.find("×"))
            assertEquals(109, chat.historyPosition)
            scene.click("返回")
            assertEquals(Panel.Options, state.panel)
            chat.select(a)
            scene.settle()
            scene.click("背包")
            assertNotNull(scene.find("背包是空的"))
            assertNull(scene.find("银钥匙"))
            chat.select(b)
            scene.settle()
            assertNotNull(scene.find("银钥匙"))
            host.storage(LongTermMemory.id).put("mode:${chat.preset.id}", OutputMode.Off.name)
            scene.settle()
            assertNotNull(scene.find("长期记忆提取已暂停"))
            scene.click("返回")
            scene.click("会话记忆")
            scene.click("背包")
            assertNotNull(scene.find("银钥匙"))
            assertNotNull(scene.find("长期记忆提取已暂停"))
            scene.click("银钥匙")
            assertNull(state.panel)
            assertEquals("请先处理当前草稿", chat.notice)
        }
        assertSame(b, chat.active)
        assertEquals("等等，我还有话要说", a.draft)
        assertEquals("明早再来", b.draft)
        assertEquals("""{"when":"tomorrow"}""", b.draftData)
        assertEquals(before, log.position(chat, a))
        assertTrue(requests.isEmpty())
    }

    @Test fun inventoryKeepsTheItemAndOnlySendsTheEditedDraftOnSubmit() = runBlocking {
        val state = sample()
        state.library.predictReply = false
        state.library.predictSuffix = true
        state.library.predictionDelay = 0
        val chat = state.current
        val (a, b) = chat.branches
        a.draft = "先等一等"
        chat.select(b)
        val messages = chat.messages.toList()
        val host = state.plugins.native
        val before = host.inventory(chat)
        ImageComposeScene(320, 700) {
            LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) {
                Surface { ChatScreen(state, {}, {}) }
                ChatPanel(state, state.panel) { state.panel = it }
            }
        }.use { scene ->
            fun composer() = assertNotNull(scene.find("消息输入框")).config
            fun edit(text: String) {
                assertTrue(composer()[SemanticsActions.SetText].action!!(AnnotatedString(text)))
                scene.settle()
            }
            scene.settle()
            scene.click("会话选项")
            scene.click("背包")
            val row = assertNotNull(scene.find("银钥匙"))
            assertTrue(row.boundsInRoot.height >= 48 && row.boundsInRoot.right <= 320)
            scene.click("填入草稿")
            assertNull(state.panel)
            assertEquals("我拿出银钥匙", composer()[SemanticsProperties.EditableText].text)
            assertNull(b.draftData)
            edit("我把银钥匙交给阿遥")
            assertEquals("我把银钥匙交给阿遥", chat.draft)
            assertEquals(before, host.inventory(chat))
            edit("")
            assertEquals("", chat.draft)
            assertEquals(before, host.inventory(chat))
            assertTrue(composer()[SemanticsActions.RequestFocus].action!!())
            scene.settle()
            assertTrue(composer()[SemanticsProperties.Focused])
            state.showMemory(chat.messages.last().id)
            scene.settle()
            scene.click("概览")
            scene.click("背包")
            scene.click("银钥匙")
            assertNull(state.panel)
            assertNull(scene.find("填入草稿"))
            assertFalse(composer()[SemanticsProperties.Focused])
            assertEquals("我拿出银钥匙", chat.draft)
            val action = "我拿出银钥匙，问守卫能开哪扇门"
            edit(action)
            assertEquals(messages, chat.messages)
            assertTrue(requests.isEmpty())
            scene.click("发送")
            withTimeout(5000) { while (chat.busy) delay(10) }
            assertEquals(action, requests.flatten().single { it.purpose == PromptPurpose.Turn }.text)
            assertEquals("", chat.draft)
            assertEquals("先等一等", a.draft)
            assertEquals(before, host.inventory(chat))
        }
    }

    @Test fun mappedInventoryIsIndependentOfMemoryAndTheTavernPanel() = runBlocking {
        val state = sample()
        val chat = state.current
        state.plugins.native.select(chat.id, "off")
        val data = Json.parseToJsonElement("""{"主角":{"行囊":{"怀表":{"数量":1,"说明":"表盖刻着一只飞鸟"},"绷带":2}}}""").jsonObject
        val key = chat.messages.last().variableKey
        chat.active.tavernFrames = TavernFrames(stats = mapOf(key to data))
        ImageComposeScene(360, 700) {
            LuminaTheme(true) {
                Surface { ChatScreen(state, {}, {}) }
                ChatPanel(state, state.panel) { state.panel = it }
            }
        }.use { scene ->
            scene.settle()
            // 进入会话时可能已有回复预测请求，查看背包不应再触发请求。
            val before = requests.toList()
            scene.click("会话选项")
            assertNull(scene.find("背包"))
            chat.role = chat.role.withInventoryPath(listOf("主角", "行囊"))
            scene.settle()
            scene.click("背包")
            for (label in listOf("怀表", "表盖刻着一只飞鸟", "× 1", "绷带", "× 2")) assertNotNull(scene.find(label), label)
            assertNull(scene.find("长期记忆提取已暂停"))
            scene.click("怀表")
            assertNull(state.panel)
            assertEquals("我拿出怀表", chat.draft)
            assertEquals(data, chat.active.tavernFrames.stat(chat.messages.last()))
            assertEquals(before, requests)
            scene.click("会话选项")
            scene.click("背包")
            val empty = Json.parseToJsonElement("""{"主角":{"行囊":[]}}""").jsonObject
            chat.active.tavernFrames = TavernFrames(stats = mapOf(key to empty))
            scene.settle()
            assertNotNull(scene.find("背包是空的"))
            assertNull(scene.find("怀表"))
            scene.click("返回")
            assertNotNull(scene.find("背包"))
            assertEquals(before, requests)
        }
        assertEquals(TavernPanelLayout.Hidden, state.tavernPanelLayout)
    }

    @Test fun overviewAndTabsStayReadOnlyAcrossThemesAndDuringPaging() = runBlocking {
        for ((width, dark, theme) in listOf(Triple(320, false, AppearanceSettings()), Triple(360, true, AppearanceSettings()),
            Triple(720, false, AppearanceSettings(seed = 0xff236b58.toInt())))) {
            val state = sample()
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
                scene.click("长期记忆", frames = 6)
                val incoming = assertNotNull(scene.find("连续阅读")).positionInRoot.x
                assertTrue(incoming > start && incoming < width)
                scene.settle()
                assertNotNull(scene.find("周日"))
                assertNull(scene.find("周五"))
                scene.click("连续阅读")
                scene.click("分类档案")
                scene.click("物品")
                for (label in listOf("名称", "持有者", "数量")) {
                    val bounds = assertNotNull(scene.find(label)).boundsInRoot
                    assertTrue(bounds.width > 0 && bounds.right <= width)
                }
                assertNull(scene.find("持有状态"))
                scene.click("概览")
                assertEquals(start, assertNotNull(scene.find("剧情回顾")).boundsInRoot.left)
            }
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun recentMessagesKeepTheirOwnJumpTargetsAcrossBlankLinesAndUnpairedTurns() = runBlocking {
        val state = sample()
        val chat = state.current
        val messages = chat.active.messages
        messages[136] = messages[136].copy(fromUser = true)
        messages[138] = messages[138].copy("清晨 · 东码头\n\n  船靠岸了。")
        var closed = false
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, { closed = it == null }) } }
        }.use { scene ->
            scene.settle()
            for (n in listOf(135, 136, 137, 138, 140)) assertNotNull(scene.find("对话 $n"))
            scene.click("清晨 · 东码头 船靠岸了。")
            assertTrue(closed)
            assertEquals(139, chat.historyPosition)
            assertEquals("清晨 · 东码头\n\n  船靠岸了。", messages[138].text)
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
            assertTrue(firstSource.config[SemanticsActions.OnClick].action!!())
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
            scene.fill("消息序号", "110")
            assertNotNull(scene.find("关联摘要已停用"))
            scene.fill("消息序号", "132")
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
            assertNull(scene.find("消息序号"))
            scene.click("按消息序号查看")
            scene.fill("消息序号", "4")
            assertNotNull(scene.find("尚未压缩"))
            scene.click("全部")
            assertNull(scene.find("消息序号"))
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
            scene.click("更新")
            scene.awaitLabel("36 条待整理")
            scene.click("在钟楼碰面")
            assertNotNull(scene.find("来源 · 第 117–120 条"))
            scene.click("更新")
            scene.awaitLabel("已更新长期记忆 · 36 条消息")
            assertNull(scene.find("更新"))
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
            scene.settle()
            scene.click("长期记忆")
            assertNull(scene.find("更新"))
            scene.click("长期记忆更多操作")
            scene.click("重建长期记忆")
            assertTrue(requests.isEmpty())
            scene.click("确认重建")
            withTimeout(5000) { while (chat.active.previousMemoryVersion == null) delay(10) }
            scene.settle()
            assertNotNull(scene.find("在钟楼碰面"))
            assertNull(scene.find("周日"))
            scene.click("长期记忆更多操作")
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
        val chat = state.current
        val log = state.plugins.native.log(chat)
        val summary = "归还银钥匙。" + "阿遥在码头等了很久，直到最后一班船靠岸。".repeat(4)
        log.append(chat.messages.take(63), listOf(Change("M4", summary)), evidence = MemorySource(61..62))
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("分类档案")
            scene.click("事件")
            val result = assertNotNull(scene.find("经过与结果"))
            assertTrue(result.boundsInRoot.width > 0 && result.boundsInRoot.right <= 320)
            val preview = assertNotNull(scene.find(summary)).boundsInRoot.height
            scene.click("归还银钥匙")
            assertTrue(assertNotNull(scene.find(summary)).boundsInRoot.height > preview)
            assertNull(scene.find("修改事件总结"))
            assertNotNull(scene.find("来源 · 第 62–63 条"))
            scene.click("编辑")
            scene.fill("经过与结果", "亲手交还银钥匙")
            scene.click("保存")
            assertNotNull(scene.find("亲手交还银钥匙"))
            scene.click("亲手交还银钥匙")
            scene.click("新增记忆")
            scene.fill("经过与结果", "重逢")
            scene.click("场所")
            scene.click("东码头 · 海港")
            scene.click("保存")
            assertEquals(2, log.position(chat).eventsAt("M2").size)
            scene.click("重逢")
            scene.click("编辑")
            scene.click("场所")
            scene.click("清空")
            scene.click("保存")
        }
        val position = log.position(chat)
        val event = position.eventsAt("M2").single()
        assertEquals("亲手交还银钥匙", event.fact.fields["summary"])
        assertContains(position.directory("海港"), event)
        assertEquals(mapOf("summary" to "重逢"), position.table("event")!!.rows.last().fact.fields)
        assertTrue(requests.isEmpty())
    }

    @Test fun directoryMovesOnlyTheSelectedKeyAndClearsJustItsQuantity() = runBlocking {
        val state = sample()
        val chat = state.current
        val (a, b) = chat.branches
        val host = state.plugins.native
        val log = host.log(chat)
        val bag = "我/背包/钥匙"
        val moved = "阿遥/物品/钥匙"
        chat.draft = "等我回来"
        log.append(a.messages.take(80), listOf("银制", "铜制").map {
            Change(null, null, bag, "item", mapOf("name" to "钥匙", "owner" to "我", "quantity" to "1", "description" to it))
        })
        val (silver, copper) = log.position(chat).directory(bag).map { it.fact }
        chat.select(a, 125)
        ImageComposeScene(320, 720) {
            LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("目录浏览")
            scene.click("我")
            scene.click("背包")
            assertNotNull(scene.find("铜制"))
            scene.click("银制")
            scene.click("编辑")
            assertNull(scene.find("此位置由"))
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("保存")).config)
            scene.fill("目录", moved)
            scene.fill("持有者", "阿遥")
            scene.fill("数量", "")
            scene.click("保存")
            assertNull(scene.find("银制"))
            assertNotNull(scene.find("铜制"))
            scene.click("目录浏览")
            scene.click("分类档案")
            scene.click("物品")
            val silverRow = scene.nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } == listOf("钥匙", "阿遥", "—")
            }
            assertTrue(silverRow.config[SemanticsActions.OnClick].action!!.invoke())
            scene.settle()
            assertNotNull(scene.find("银制"))
            assertNotNull(scene.find(moved))
            scene.click("分类档案")
            scene.click("连续阅读")
            scene.click("物品")
            scene.click("银制")
            scene.click("编辑")
            assertNotNull(scene.find("修改物品"))
            scene.click("取消")
        }
        val position = log.position(chat)
        val updated = position.table("item")!!.rows.single { it.fact.id == silver.id }.fact
        assertEquals(moved, updated.path)
        assertEquals(silver.fields - "quantity" + ("owner" to "阿遥"), updated.fields)
        assertEquals(copper, position.directory(bag).single().fact)
        assertEquals(copper.id, host.inventory(chat)!!.items.single().id)
        assertEquals(listOf(silver, copper), log.position(chat, a, 124).directory(bag).map { it.fact })
        assertEquals(listOf(silver, copper), log.position(chat, b).directory(bag).map { it.fact })
        assertEquals(125, chat.historyPosition)
        assertEquals("等我回来", chat.draft)
        assertTrue(requests.isEmpty())
    }

    @Test fun reopeningKeepsOnlyTheSelectedMemoryView() = runBlocking {
        val state = sample()
        var closed = false
        fun panel() = ImageComposeScene(360, 780) {
            LuminaTheme(false) { Surface { MemoryPanel(state, { closed = it == null }, {}) } }
        }
        panel().use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.awaitLabel("更新")
            scene.click("归还银钥匙")
            scene.click("银钥匙")
            assertNotNull(scene.find("来源 · 第 62–63 条"))
            assertNotNull(scene.find("持有者"))
            assertNull(scene.find("修改物品"))
            scene.click("归还银钥匙")
            assertNull(scene.find("来源 · 第 62–63 条"))
            scene.click("物品")
            assertNull(scene.find("周日"))
            scene.click("连续阅读")
            scene.click("目录浏览")
            scene.click("我")
            assertNull(scene.find("持有者"))
            scene.click("概览")
            scene.click("长期记忆")
            assertNotNull(scene.find("当前位置"))
            scene.click("目录浏览")
            scene.click("连续阅读")
            assertNotNull(scene.find("持有者"))
            assertNull(scene.find("周日"))
            scene.click("其他")
            assertNotNull(scene.find("周日"))
            assertNull(scene.find("银钥匙"))
            scene.click("连续阅读")
            scene.click("目录浏览")
        }
        panel().use { scene ->
            scene.settle()
            scene.click("长期记忆")
            assertNotNull(scene.find("目录浏览"))
            assertNotNull(scene.find("未分类"))
            scene.click("目录浏览")
            scene.click("连续阅读")
            assertNotNull(scene.find("银钥匙"))
            assertNull(scene.find("持有者"))
            scene.click("归还银钥匙")
            scene.click("来源 · 第 62–63 条")
            assertTrue(closed)
            assertEquals(62, state.current.historyPosition)
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun switchingViewsReturnsToTheSameReadingPosition() = runBlocking {
        val state = sample()
        val chat = state.current
        state.plugins.native.log(chat).append(chat.messages, (1..40).map { Change(null, "约定 $it") })
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.awaitLabel("更新")
            val list = scene.nodes().single {
                SemanticsActions.ScrollToIndex in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config
            }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(20))
            scene.settle()
            val top = assertNotNull(scene.find("约定 20")).positionInRoot.y
            scene.click("连续阅读")
            scene.click("分类档案")
            scene.click("分类档案")
            scene.click("连续阅读")
            assertEquals(top, assertNotNull(scene.find("约定 20")).positionInRoot.y)
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun emptyMemoryOffersManualEntryAlongsideExtraction() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.select(chat.active, 7)
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("阶段摘要")
            scene.awaitLabel("暂无需压缩")
            scene.click("长期记忆")
            scene.awaitLabel("整理长期记忆")
            val title = assertNotNull(scene.find("暂无长期记忆")).boundsInRoot
            val detail = assertNotNull(scene.find("可从当前会话的 7 条消息中整理")).boundsInRoot
            val organize = assertNotNull(scene.find("整理长期记忆")).boundsInRoot
            assertTrue(detail.top > title.bottom && organize.top - detail.bottom >= 20)
            assertTrue(organize.width >= 165 && organize.height >= 48)
            assertNull(scene.find("连续阅读"))
            scene.click("手动新增")
            scene.click("普通记忆")
            scene.fill("内容", "在书店见")
            scene.click("保存")
            assertNotNull(scene.find("在书店见"))
            assertNotNull(scene.find("连续阅读"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun extendedFieldsKeepUnitsAndOnlyShowMissingValuesInArchiveRows() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        val heal = MemoryColumn("heal", "使用后恢复", "number", "HP")
        log.append(chat.messages, listOf("小药" to "20", "大药" to "50").map { (name, hp) ->
            Change(null, null, "我/背包", "item", mapOf("name" to name, "heal" to hp), listOf(heal))
        })
        ImageComposeScene(320, 740) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("物品")
            scene.click("银钥匙")
            assertNull(scene.find("使用后恢复"))
            scene.click("小药")
            assertNotNull(scene.find("20HP"))
            scene.click("连续阅读")
            scene.click("目录浏览")
            scene.click("我")
            scene.click("大药")
            assertNotNull(scene.find("50HP"))
            scene.click("目录浏览")
            scene.click("分类档案")
            scene.click("物品")
            scene.click("银钥匙")
            assertNotNull(scene.find("使用后恢复"))
            assertTrue(scene.nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "—" })
            scene.click("编辑")
            scene.fill("使用后恢复 (HP)", "无")
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("保存")).config)
            scene.fill("使用后恢复 (HP)", "30")
            scene.click("保存")
            assertNotNull(scene.find("30HP"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun mappedInventoryHidesOwnershipAndQuantityInTableAndDetails() = runBlocking {
        val state = sample()
        val chat = state.current
        chat.role = chat.role.withInventoryPath(listOf("主角", "行囊"))
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("分类档案")
            scene.click("物品")
            scene.click("银钥匙")
            assertNotNull(scene.find("说明"))
            for (label in listOf("持有者", "阿遥", "持有状态", "数量")) assertNull(scene.find(label))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun backLeavesOnlyTheVisibleMemoryLevelBeforeReturningToOptions() = runBlocking {
        val state = sample()
        val chat = state.current
        state.plugins.native.log(chat).append(chat.messages, listOf(Change(null, "看星星", "我/梦境/白塔")))
        val back = object : NavigationEventInput() {
            fun press() = dispatchOnBackCompleted()
        }
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
        }
        var exits = 0
        val exit = { exits += 1 }
        ImageComposeScene(320, 700) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false) { Surface { SheetPages(exit) { MemoryPanel(state, {}, exit) } } }
            }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("目录浏览")
            scene.click("我")
            scene.click("梦境")
            assertNotNull(scene.find("看星星"))
            scene.click("返回")
            assertNull(scene.find("看星星"))
            assertNotNull(scene.find("梦境"))
            back.press()
            scene.settle()
            assertNotNull(scene.find("未分类"))
            scene.click("未分类")
            scene.click("返回")
            assertNotNull(scene.find("海港"))
            scene.click("我")
            scene.click("目录浏览")
            scene.click("分类档案")
            scene.click("物品")
            back.press()
            scene.settle()
            assertNotNull(scene.find("最近更新"))
            assertEquals(0, exits)
            scene.click("返回")
            assertEquals(1, exits)
            scene.click("分类档案")
            scene.click("目录浏览")
            assertNotNull(scene.find("梦境"))
            scene.click("概览")
            back.press()
            scene.settle()
            assertEquals(2, exits)
        }
    }

    @Test fun browsingAndEditingContentPreservesTheOriginalPath() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        val path = "/我/梦境/白塔/"
        log.append(chat.messages.take(45), listOf(Change(null, "塔顶看星星", path)))
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("目录浏览")
            scene.click("我")
            scene.click("梦境")
            scene.click("塔顶看星星")
            scene.click("编辑")
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("保存")).config)
            scene.fill("内容", "塔顶看月亮")
            scene.click("保存")
            assertNotNull(scene.find("塔顶看月亮"))
            scene.click("新增记忆")
            scene.click("普通记忆")
            scene.fill("内容", "塔顶看日出")
            scene.fill("目录", "我/梦境/白塔")
            scene.click("覆盖原记忆")
            assertNotNull(scene.find("现有内容"))
            assertNotNull(scene.find("塔顶看月亮"))
            assertNotNull(scene.find("覆盖后"))
            assertNotNull(scene.find("塔顶看日出"))
            scene.click("取消")
            assertEquals("塔顶看月亮", log.position(chat).directory("我/梦境").single().fact.content)
            scene.click("覆盖原记忆")
            scene.click("确认覆盖")
            assertNotNull(scene.find("塔顶看日出"))
            assertNull(scene.find("塔顶看月亮"))
        }
        assertEquals(path, log.position(chat).directory("我/梦境").single().fact.path)
        assertTrue(requests.isEmpty())
    }

    @Test fun changingTheSourceWhileEditingCannotMoveUnpreviewedContent() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        chat.select(chat.active, 10)
        log.append(chat.messages, listOf(Change(null, "看日落", "约定"), Change(null, "看海", "计划")))
        val source = log.at(chat.messages).last().id
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("看海")
            scene.click("编辑")
            scene.fill("目录", "约定")
            scene.click("覆盖原记忆")
            log.append(chat.messages, listOf(Change(source, "看雪")), evidence = MemorySource(8..9))
            scene.settle()
            assertNull(scene.find("确认覆盖"))
            assertNotNull(scene.find("记忆已变化，请关闭后重新编辑"))
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("覆盖原记忆")).config)
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("遗忘")).config)
            scene.click("取消")
            assertNotNull(scene.find("看雪"))
            assertNotNull(scene.find("看日落"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun movingIntoAnOccupiedDirectoryPreviewsBothPathsBeforeSaving() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        chat.select(chat.active, 10)
        log.append(chat.messages.take(8), listOf(Change(null, "看日落", "约定"), Change(null, "看海", "计划")),
            evidence = MemorySource(6..7))
        val original = log.at(chat.messages)
        ImageComposeScene(320, 700) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("看海")
            scene.click("编辑")
            scene.fill("目录", "/约定/")
            scene.fill("内容", "看星星")
            scene.click("覆盖原记忆")
            assertNotNull(scene.find("计划 → 约定"))
            assertNotNull(scene.find("移出前"))
            assertNotNull(scene.find("目标原内容"))
            assertNotNull(scene.find("看日落"))
            assertNotNull(scene.find("看星星"))
            scene.click("取消")
            assertEquals(original, log.at(chat.messages))
            scene.click("覆盖原记忆")
            scene.click("确认覆盖")
            assertEquals("看星星", log.at(chat.messages).single().content)
            assertEquals(original.first().id, log.at(chat.messages).single().id)
            scene.click("长期记忆更多操作")
            scene.click("变更记录")
            scene.awaitLabel("移动并覆盖 · 计划 → 约定")
            scene.click("历史版本 · 计划")
            scene.awaitLabel("此目录当前没有普通记忆")
            assertNotNull(scene.find("看海"))
            scene.click("提取 · 第 7–8 条")
            assertEquals(7, chat.messages.size)
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun trialAtTheReadingPositionKeepsTheDraftAndOpensOnlyTheSelectedSource() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        chat.select(chat.active, 10)
        chat.draft = "原有草稿"
        log.append(chat.messages.take(8), listOf(
            Change(null, "白帆", "我/暗号"), Change(null, "蓝伞", "我/行李"),
            Change(null, "红灯"), Change(null, "小船"), Change(null, "飞鸟"), Change(null, "月色"),
            Change(null, "对话 5", table = "event")
        ), evidence = MemorySource(6..7))
        val before = log.lastSequence
        for ((width, dark, theme) in listOf(Triple(320, false, AppearanceSettings()),
            Triple(360, true, AppearanceSettings(seed = 0xff236b58.toInt())))) {
            chat.select(chat.active, 10)
            ImageComposeScene(width, 700) {
                LuminaTheme(dark, theme) { Surface { MemoryPanel(state, {}) } }
            }.use { scene ->
                scene.settle()
                scene.click("长期记忆")
                scene.click("长期记忆更多操作")
                scene.click("试问一句")
                val field = assertNotNull(scene.find("试问内容"))
                assertEquals("原有草稿", field.config[SemanticsProperties.EditableText].text)
                scene.fill("试问内容", "还记得暗号吗")
                assertNull(scene.find("会带入"))
                scene.click("试问")
                scene.awaitLabel("会带入 5")
                assertNotNull(scene.find("本轮「暗号」"))
                assertNull(scene.find("周日"))
                val source = chat.active.messages[6]
                chat.active.messages[6] = source.copy(extensions = hiddenExtension(0))
                scene.awaitLabel("当前没有可用依据")
                assertNull(scene.find("白帆"))
                assertNull(scene.find("未带入"))
                chat.active.messages[6] = source
                scene.awaitLabel("会带入 5")
                scene.click("已在前文 1")
                assertNotNull(scene.find("近期原文"))
                scene.click("未带入 1")
                assertNotNull(scene.find("蓝伞"))
                assertNotNull(scene.find("未匹配"))
                scene.fill("试问内容", "行李")
                assertNull(scene.find("未匹配"))
                scene.click("试问")
                scene.awaitLabel("本轮「行李」")
                assertEquals(10, chat.historyPosition)
                scene.click("来源 · 第 7–8 条")
                assertEquals(7, chat.historyPosition)
                assertNull(scene.find("试问内容"))
                assertEquals("原有草稿", chat.draft)
            }
        }
        assertEquals(before, log.lastSequence)
        assertTrue(requests.isEmpty())
    }

    @Test fun pathHistoryPreviewsAndRestoresWithoutChangingOtherPaths() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        val path = "我/灯塔"
        log.append(chat.messages.take(30), listOf(Change(null, "红灯", path)))
        log.append(chat.messages, listOf(Change(null, "绿灯", path)))
        val other = log.at(chat.messages).filterNot { it.path == path }
        ImageComposeScene(320, 720) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("绿灯")
            scene.click("历史版本")
            scene.awaitLabel("版本 2 · 当前版本")
            scene.click("恢复此版")
            assertNotNull(scene.find("恢复后"))
            assertNotNull(scene.find("红灯"))
            scene.click("取消")
            assertEquals("绿灯", log.at(chat.messages).last().content)
            scene.click("恢复此版")
            scene.click("确认恢复")
            scene.awaitLabel("版本 3 · 当前版本 · 恢复自版本 1")
            scene.click("返回")
            assertNotNull(scene.find("红灯"))
            scene.click("长期记忆更多操作")
            scene.click("变更记录")
            scene.awaitLabel("恢复 · 我/灯塔")
            assertNotNull(scene.find("变更前"))
            assertNotNull(scene.find("变更后"))
            scene.click("历史版本")
            scene.awaitLabel("版本 3 · 当前版本")
            scene.click("返回")
            assertNotNull(scene.find("变更记录"))
            scene.click("返回")
            assertNotNull(scene.find("连续阅读"))
        }
        assertEquals(other, log.at(chat.messages).filterNot { it.path == path })
        assertEquals("红灯", log.at(chat.messages).last().content)
        assertTrue(requests.isEmpty())
    }

    @Test fun emptyHistoryCanRecoverAForgottenPathAtASharedTurn() = runBlocking {
        val state = sample()
        val chat = state.current
        state.plugins.installed.clear()
        assertNull(state.plugins.native.provider(chat))
        val log = state.plugins.native.log(chat)
        chat.select(chat.active, 10)
        log.append(chat.messages, listOf(Change(null, "银铃", "信物")))
        log.append(chat.messages, listOf(Change(log.at(chat.messages).single().id, null)))
        ImageComposeScene(320, 700) {
            LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            assertNotNull(scene.find("暂无长期记忆"))
            scene.click("长期记忆更多操作")
            scene.click("变更记录")
            scene.awaitLabel("遗忘 · 信物")
            assertNull(scene.find("周五"))
            scene.click("历史版本")
            scene.awaitLabel("此目录当前没有普通记忆")
            scene.click("恢复此版")
            assertNotNull(scene.find("第 10 条起生效 · 2 个分支共用"))
            scene.click("确认恢复")
            scene.awaitLabel("版本 2 · 当前版本")
            chat.select(chat.branches.last(), 9)
            scene.settle()
            assertNull(scene.find("银铃"))
            assertNull(scene.find("版本 2 · 当前版本"))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun sharedDirectoryAddsAndForgetsAtTheReadingPosition() = runBlocking {
        val state = sample()
        val chat = state.current
        val log = state.plugins.native.log(chat)
        chat.select(chat.active, 35)
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("连续阅读")
            scene.click("目录浏览")
            assertNull(scene.find("周五"))
            scene.click("未分类")
            scene.click("周五")
            scene.click("编辑")
            scene.fill("目录", "我/约定")
            scene.click("保存")
            assertNotNull(scene.find("此目录暂无记忆"))
            scene.click("未分类")
            scene.click("我")
            assertNotNull(scene.find("周五"))
            scene.click("新增记忆")
            scene.click("场所")
            assertNotNull(scene.find("此位置由 2 个分支共用"))
            scene.fill("名称", "灯塔")
            scene.click("保存")
            scene.click("目录浏览")
            scene.click("分类档案")
            scene.click("场所")
            assertNotNull(scene.find("灯塔"))
            chat.select(chat.active, 64)
            scene.settle()
            scene.click("灯塔")
            scene.click("编辑")
            scene.click("遗忘")
            assertNotNull(scene.find("从第 64 条消息起，2 个分支"))
            scene.click("取消")
            assertTrue(log.position(chat).entries.any { it.fact.content == "灯塔" })
            scene.click("遗忘")
            scene.click("确认遗忘")
            assertNull(scene.find("灯塔"))
        }
        for (branch in chat.branches) {
            fun tower(at: Int) = log.position(chat, branch, at).table("place")!!.rows.singleOrNull { it.fact.content == "灯塔" }
            assertNull(tower(34))
            assertEquals("我", tower(35)?.fact?.path)
            assertNotNull(tower(63))
            assertNull(tower(64))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun laterEditsLeaveEarlierCorrectionsToOtherFieldsIntact() = runBlocking {
        val state = sample()
        val chat = state.current
        val (a, b) = chat.branches
        val log = state.plugins.native.log(chat)
        ImageComposeScene(360, 740) {
            LuminaTheme(false) { Surface { MemoryPanel(state, {}) } }
        }.use { scene ->
            scene.settle()
            scene.click("长期记忆")
            scene.click("银钥匙")
            scene.click("编辑")
            scene.fill("说明", "刻有星纹")
            scene.click("保存")
            chat.select(b)
            scene.settle()
            scene.click("周五")
            scene.click("编辑")
            scene.fill("目录", "约定")
            scene.click("保存")
            chat.select(b, 20)
            scene.settle()
            scene.click("编辑")
            scene.fill("内容", "未保存的修改")
            chat.select(a, 20)
            scene.settle()
            assertNull(scene.find("修改记忆"))
            scene.click("银钥匙")
            scene.click("编辑")
            scene.fill("目录", "我/纪念品")
            scene.click("保存")
            scene.click("银钥匙")
            scene.click("周五")
            scene.click("编辑")
            scene.fill("内容", "周六")
            scene.click("保存")
        }
        val key = log.position(chat, a, 140).directory("我/纪念品").single().fact
        assertEquals("刻有星纹", key.fields["description"])
        assertEquals("阿遥", key.fields["owner"])
        assertEquals("周六", log.position(chat, b).directory("约定").single().fact.content)
        assertEquals("周日", log.at(a.messages).first().content)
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
            scene.click("编辑")
            assertNotNull(scene.find("此位置由 2 个分支共用"))
            scene.fill("内容", "周六")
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
