package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.ui.theme.LocalCompactLayout
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class BranchOverviewTest {
    private val back = object : NavigationEventInput() {
        fun press() = dispatchOnBackCompleted()
    }
    private val owner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    }
    private var time = 0L
    private fun ImageComposeScene.settle() = repeat(24) {
        time += 16_666_667L
        render(time).close()
    }
    private fun ImageComposeScene.find(label: String) = semanticsOwners.single()
        .getAllSemanticsNodes(mergingEnabled = true).lastOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }
    private fun ImageComposeScene.click(label: String) {
        assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!())
        settle()
    }
    // 退回时总览需要保留滚动位置，只检查最上层原文列表。
    private fun ImageComposeScene.readerTexts(): List<String> {
        val nodes = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        val reader = nodes.last { SemanticsProperties.VerticalScrollAxisRange in it.config }
        return nodes.filter { node -> generateSequence(node.parent) { it.parent }.any { it.id == reader.id } }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    }

    @Test
    fun openingAndClosingGroupsKeepsCurrentUntilSelectingAMessage() {
        val state = AppState(false)
        val path = (1..6).map { ChatMessage(it, it - 1, false, "消息 $it") }
        val main = Branch(1, path)
        val other = Branch(2, path.take(1) + ChatMessage(7, 1, true, "另一条路线"))
        val short = Branch(3, path.take(1))
        val chat = state.createChat(state.current.role, "", "", listOf(main, other, short))
        ImageComposeScene(440, 400) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false) { BranchOverview(chat, state.plugins.native.log(chat)) {} }
            }
        }.use { scene ->
            scene.settle()
            scene.click("另有 1 条分支")
            assertTrue(assertNotNull(scene.find("分支在此结束")).boundsInRoot.height > 0f)
            scene.click("收起其他分支")
            scene.click("展开 3 条消息")
            assertNotNull(scene.find("消息 4"))
            scene.click("收起 3 条消息")
            assertNull(scene.find("消息 4"))
            scene.click("定位当前消息")
            assertNotNull(scene.find("消息 6"))
            assertSame(main, chat.active)
            assertFalse(chat.inHistory)
            scene.click("展开 3 条消息")
            scene.click("消息 4")
            assertEquals(4, chat.historyPosition)
            chat.returnToOrigin()
            assertEquals(6, chat.messages.last().id)
        }
    }

    @Test
    fun comparisonFollowsBothBranchTipsUntilSwitching() {
        val state = AppState(false)
        val main = Branch(1, listOf(ChatMessage(1, 0, true, "去钟楼")))
        val port = Branch(2, listOf(ChatMessage(2, 0, false, "抵达码头"), ChatMessage(3, 2, true, "找船长")))
        val chat = state.createChat(state.current.role, "", "", listOf(main, port))
        ImageComposeScene(360, 700) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false) { BranchOverview(chat, state.plugins.native.log(chat)) {} }
            }
        }.use { scene ->
            scene.settle()
            scene.click("对照，抵达码头")
            assertNotNull(scene.find("后续 1 条"))
            assertEquals(2, scene.readerTexts().count { it == "暂无记录" })
            // 后台请求超限时，原输入回到发起分支的草稿。
            port.draft = port.messages.removeAt(port.messages.lastIndex).text
            scene.settle()
            assertNull(scene.find("后续 1 条"))
            main.messages.add(ChatMessage(4, 1, false, "守卫打开了门"))
            main.summaries.add(MemorySummary(1, 2, 1, null, "来到钟楼"))
            scene.settle()
            val preview = scene.readerTexts()
            assertTrue("来到钟楼" in preview && "守卫打开了门" in preview)
            assertSame(main, chat.active)
            scene.click("切换到对照分支")
            assertEquals(preview, scene.readerTexts())
            assertSame(port, chat.active)
            assertFalse(chat.inHistory)
            assertEquals("抵达码头", chat.messages.last().text)
            assertEquals("找船长", chat.draft)
        }
    }

    @Test
    fun readingBothSidesInHistoryDoesNotSwitchUntilConfirmed() = runBlocking {
        var requests = 0
        val state = AppState(false, client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                requests++
                return null
            }
        })
        val fork = ChatMessage(1, 0, false, "拿怀表来换。")
        val main = Branch(1, listOf(fork, ChatMessage(2, 1, true, "交出怀表"),
            ChatMessage(3, 2, false, "收到钥匙"), ChatMessage(4, 3, true, "打开密室")))
        val port = Branch(2, listOf(fork, ChatMessage(5, 1, true, "保留怀表"),
            ChatMessage(6, 5, false, "走出钟楼"), ChatMessage(7, 6, true, "找到船长")), draft = "去登船", visited = 8)
        val inn = Branch(3, port.messages.take(3) + ChatMessage(8, 6, true, "去旅馆"), visited = 5)
        val chat = state.createChat(state.current.role, "", "", listOf(main, inn, port))
        val log = state.plugins.native.log(chat)
        log.append(main.messages.take(1), listOf(Change(null, "怀表来自钟楼"), Change(null, "仍在手中", "我/怀表")))
        log.append(main.messages.take(3), listOf(Change("M2", "交给了守卫")))
        log.append(main.messages, listOf(Change(null, "密室的秘密")))
        log.append(port.messages, listOf(Change(null, "船长认出了怀表")))
        main.summaries.add(MemorySummary(1, 4, 3, null, "进入密室后的回顾"))
        port.summaries.add(MemorySummary(1, 4, 3, null, "沿河来到码头"))
        chat.select(main, 3)
        chat.draft = "等我回来"
        val visits = chat.branches.map { it.visited }
        var closed = false
        ImageComposeScene(320, 980) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalCompactLayout provides true) {
                LuminaTheme(true, AppearanceSettings(seed = 0xff316454.toInt())) {
                    BranchOverview(chat, log) { closed = true }
                }
            }
        }.use { scene ->
            scene.settle()
            scene.click("对照，保留怀表")
            assertNotNull(scene.find("共同分叉点"))
            assertNotNull(scene.find("后续 1 条"))
            assertNotNull(scene.find("后续 2 条"))
            val preview = scene.readerTexts()
            assertEquals(1, preview.count { it == "我/怀表" })
            assertEquals(1, preview.count { it == "怀表来自钟楼" })
            assertEquals(2, preview.count { it == "暂无记录" })
            assertTrue("沿河来到码头" in preview && "进入密室后的回顾" !in preview)
            assertTrue("船长认出了怀表" in preview && "密室的秘密" !in preview)
            assertTrue("交给了守卫" in preview && "仍在手中" in preview)
            scene.click("查看当前分支原文")
            assertNotNull(scene.find("当前分支原文"))
            assertEquals(listOf("交出怀表", "收到钥匙"), scene.readerTexts())
            back.press()
            scene.settle()
            scene.click("查看对照分支原文")
            assertNotNull(scene.find("对照分支原文"))
            assertEquals(listOf("保留怀表", "走出钟楼", "找到船长"), scene.readerTexts())
            scene.click("返回")
            back.press()
            scene.settle()
            assertNotNull(scene.find("分支总览"))
            assertNull(scene.find("分支对照"))
            assertFalse(closed)
            assertSame(main, chat.active)
            assertEquals(3, chat.historyPosition)
            assertEquals("等我回来", chat.draft)
            assertEquals(visits, chat.branches.map { it.visited })
            assertEquals(listOf("怀表来自钟楼", "交给了守卫"), log.position(chat).entries.map { it.fact.content })
            scene.click("对照，保留怀表")
            scene.click("切换到对照分支")
            assertTrue(closed)
            assertSame(port, chat.active)
            assertFalse(chat.inHistory)
            assertEquals("找到船长", chat.messages.last().text)
            assertEquals("去登船", chat.draft)
            assertEquals("等我回来", main.draft)
            assertEquals(0, requests)
        }
    }
}
