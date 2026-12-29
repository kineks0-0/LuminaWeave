package io.github.kineks0_0.luminaweave.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.enableBuiltIn
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.character.Role as CharacterRole
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.SelectedView
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import io.github.kineks0_0.luminaweave.ui.chat.ChatScreen
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.MessageComposer
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.UnderlineTabs
import io.github.kineks0_0.luminaweave.ui.components.rememberTabPagerState
import io.github.kineks0_0.luminaweave.ui.sessions.SessionList
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ImpeccablePolishTest {
    private var time = 0L

    private fun ImageComposeScene.frame() {
        time += 16_666_667L
        render(time).close()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)

    private fun ImageComposeScene.label(text: String) = nodes().single {
        it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
    }

    private fun ImageComposeScene.button(name: String) = nodes().single {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true
    }

    private fun ImageComposeScene.click(node: SemanticsNode) {
        val point = node.boundsInRoot.center
        sendPointerEvent(PointerEventType.Press, point, timeMillis = time / 1_000_000,
            type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        frame()
        sendPointerEvent(PointerEventType.Release, point, timeMillis = time / 1_000_000,
            type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)
        frame()
    }

    @Test
    fun nativeShelfDrawsBeforeSidebarAndKeepsSearchAvailable() {
        val state = AppState(false)
        runBlocking {
            state.restore()
            state.plugins.select(null, SelectedView(state.plugins.enableBuiltIn("role-shelf"), ViewSlot.Home))
        }
        state.library.roles.addAll(listOf(CharacterRole("a", "Alpha"), CharacterRole("b", "Beta")))
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            scene.frame()
            assertTrue(scene.label("Alpha").boundsInRoot.width > 0)
            assertTrue(scene.nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == "最近会话" })
            repeat(4) { scene.frame() }
            assertTrue(scene.label("最近会话").positionInRoot.x < 0)
            fun search(query: String): List<String> {
                assertTrue(scene.nodes().single { SemanticsActions.SetText in it.config }
                    .config[SemanticsActions.SetText].action!!(AnnotatedString(query)))
                repeat(3) { scene.frame() }
                return scene.nodes().filter { it.boundsInRoot.width > 0 && it.positionInRoot.x >= 0 }
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text }
                    .filter { it == "Alpha" || it == "Beta" }
            }
            assertEquals(listOf("Beta"), search(" beta "))
            assertEquals(listOf("Alpha", "Beta"), search("   "))
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            assertTrue(scene.label("最近会话").boundsInRoot.width > 0)
        }
    }

    @Test
    fun chatLaysOutMessagesBeforePreloadingTheDrawer() {
        val state = AppState(false)
        state.current.active.messages.add(ChatMessage(1, 0, true, "第一条消息"))
        state.library.saveRole(CharacterRole("lan", "侧栏角色"))
        var restored by mutableStateOf(false)
        ImageComposeScene(360, 780) { if (restored) AppContent(state, false) {} }.use { scene ->
            fun composed(label: String) = scene.nodes().any {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
            }
            scene.frame()
            restored = true
            scene.frame()
            scene.button("消息输入框")
            assertTrue(composed("第一条消息"))
            assertFalse(composed("最近会话"))
            repeat(4) { if (!composed("最近会话")) scene.frame() }
            assertTrue(composed("最近会话"))
            assertFalse(composed("侧栏角色"))
            repeat(4) { scene.frame() }
            assertTrue(scene.label("侧栏角色").positionInRoot.x < 0)
        }
    }

    @Test
    fun openingDrawerOnFirstChatFrameShowsRecentSessions() {
        val state = AppState(false)
        state.current.active.messages.add(ChatMessage(1, 0, true, "首屏消息"))
        state.chats.add(state.createChat(state.current.role, "首屏会话", "", state.current.branches))
        var restored by mutableStateOf(false)
        ImageComposeScene(360, 780) { if (restored) AppContent(state, false) {} }.use { scene ->
            scene.frame()
            restored = true
            scene.frame()
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            assertTrue(scene.label("首屏会话").boundsInRoot.width > 0)
            assertTrue(scene.label("最近会话").boundsInRoot.width > 0)
        }
    }

    @Test
    fun hiddenDrawerExpandsRecentSessionsInOneStep() {
        val state = AppState(false)
        repeat(12) { state.chats.add(state.createChat(state.current.role, "最近 $it", "", state.current.branches)) }
        ImageComposeScene(360, 1200) { AppContent(state, false) {} }.use { scene ->
            fun count() = scene.nodes().count {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.startsWith("最近 ") == true
            }
            repeat(4) { if (count() == 0) scene.frame() }
            assertEquals(4, count())
            repeat(4) { if (count() == 4) scene.frame() }
            assertEquals(12, count())
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            assertTrue(scene.label("最近 11").boundsInRoot.width > 0)
        }
    }

    @Test
    fun sidebarPreparesRecentSessionsBeforeFirstOpen() {
        val state = AppState(false)
        state.chats.add(state.createChat(state.current.role, "已保存的会话", "", state.current.branches))
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            repeat(4) { scene.frame() }
            assertTrue(scene.label("已保存的会话").positionInRoot.x < 0)
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            assertTrue(scene.label("已保存的会话").boundsInRoot.width > 0)
            assertTrue(scene.label("最近会话").boundsInRoot.width > 0)
        }
    }

    @Test
    fun hiddenNavigationKeepsChatUnderSlidingPage() {
        val state = AppState(false)
        state.showNav = false
        repeat(30) { state.current.active.messages.add(ChatMessage(it + 1, it, true, "消息 $it")) }
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            repeat(4) { scene.frame() }
            fun transcript() = scene.nodes().single {
                SemanticsActions.ScrollToIndex in it.config && it.positionInRoot.x >= 0 &&
                    SemanticsProperties.VerticalScrollAxisRange in it.config
            }
            assertTrue(transcript().config[SemanticsActions.ScrollToIndex].action!!(5))
            repeat(6) { scene.frame() }
            val chat = transcript().id
            val offset = transcript().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue(offset > 0f)
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            scene.click(scene.label("资料库"))
            scene.frame()
            assertEquals(Tab.Library, state.tab)
            val start = scene.label("世界书").positionInRoot.x
            repeat(8) { scene.frame() }
            val moving = scene.label("世界书").positionInRoot.x
            repeat(7) { scene.frame() }
            val settling = scene.label("世界书").positionInRoot.x
            repeat(15) { scene.frame() }
            val end = scene.label("世界书").positionInRoot.x
            assertTrue(start > moving && moving > settling && settling > end)
            assertTrue(start - moving > moving - end)
            assertTrue(scene.label("世界书").boundsInRoot.width > 0)
            assertTrue(scene.label("最近会话").positionInRoot.x < 0)
            scene.click(scene.button("返回聊天"))
            repeat(6) { scene.frame() }
            assertTrue(scene.label("世界书").positionInRoot.x > end)
            repeat(24) { scene.frame() }
            assertEquals(Tab.Chat, state.tab)
            assertEquals(chat, transcript().id)
            assertEquals(offset, transcript().config[SemanticsProperties.VerticalScrollAxisRange].value())
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun visibleNavigationUsesTheSameLevelForDrawerAndBottomBar() {
        val state = AppState(false)
        state.current.active.messages.add(ChatMessage(1, 0, true, "正文\n".repeat(60)))
        state.current.active.messages.add(ChatMessage(2, 1, false, "末条回复"))
        val insets = object : PlatformWindowInsets {
            override val systemBars = PlatformInsets(getTop = { 42 }, getBottom = { 24 })
        }
        ImageComposeScene(360, 780) {
            CompositionLocalProvider(LocalPlatformWindowInsets provides insets) { AppContent(state, false) {} }
        }.use { scene ->
            repeat(4) { scene.frame() }
            val replyY = scene.label("末条回复").positionInRoot.y
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            val open = scene.label("最近会话").positionInRoot.x
            scene.click(scene.label("资料库"))
            repeat(2) { scene.frame() }
            assertEquals(Tab.Chat, state.tab)
            val closing = scene.label("最近会话").positionInRoot.x
            assertTrue(closing < open)
            repeat(40) { if (state.tab == Tab.Chat) scene.frame() }
            assertEquals(Tab.Library, state.tab)
            val atSwitch = scene.label("最近会话").positionInRoot.x
            repeat(8) {
                scene.frame()
                assertEquals(replyY, scene.label("末条回复").positionInRoot.y)
            }
            assertTrue(scene.button("打开会话侧边栏").boundsInRoot.width > 0)
            assertTrue(scene.label("世界书").boundsInRoot.width > 0)
            repeat(20) { scene.frame() }
            val closed = scene.label("最近会话").positionInRoot.x
            val progress = (open - atSwitch) / (open - closed)
            assertTrue(progress >= .8f && progress < 1f, "切页时侧栏收起进度 $progress")
            assertTrue(scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).none {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { name ->
                    name == "返回聊天" || name == "打开会话侧边栏"
                } == true
            })
            scene.click(scene.button("会话列表"))
            assertEquals(Tab.Sessions, state.tab)
            repeat(24) { scene.frame() }
            scene.click(scene.button("聊天"))
            repeat(24) { scene.frame() }
            assertEquals(Tab.Chat, state.tab)
        }
    }

    @Test
    fun bottomTabsKeepTranscriptPositionAndLibrarySection() {
        val state = AppState(false)
        repeat(30) { state.current.active.messages.add(ChatMessage(it + 1, it, true, "消息 $it")) }
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            fun settle() = repeat(24) { scene.frame() }
            fun transcript() = scene.nodes().single {
                SemanticsActions.ScrollToIndex in it.config && it.positionInRoot.x >= 0 &&
                    SemanticsProperties.VerticalScrollAxisRange in it.config
            }
            settle()
            assertTrue(transcript().config[SemanticsActions.ScrollToIndex].action!!(5))
            settle()
            val chat = transcript().id
            val offset = transcript().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue(offset > 0f)
            scene.click(scene.button("资料库"))
            settle()
            scene.click(scene.label("我的身份"))
            settle()
            val identity = scene.button("新建身份").id
            scene.click(scene.button("聊天"))
            settle()
            assertEquals(chat, transcript().id)
            assertEquals(offset, transcript().config[SemanticsProperties.VerticalScrollAxisRange].value())
            scene.click(scene.button("资料库"))
            settle()
            assertEquals(identity, scene.button("新建身份").id)
        }
    }

    @Test
    fun sessionTabKeepsScrolledRowsAndRestartsAtTopForNewSearch() {
        val state = AppState(false)
        val role = state.current.role
        val paths = state.current.branches
        repeat(42) { state.chats.add(state.createChat(role, "记录$it", "昨天", paths)) }
        state.tab = Tab.Sessions
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            fun settle() = repeat(24) { scene.frame() }
            fun list() = scene.nodes().single {
                SemanticsActions.ScrollToIndex in it.config && !it.boundsInRoot.isEmpty && it.positionInRoot.x >= 0 &&
                    SemanticsProperties.VerticalScrollAxisRange in it.config
            }
            fun search(text: String) {
                assertTrue(scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                    .single { SemanticsActions.SetText in it.config }
                    .config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
            }
            settle()
            assertTrue(list().config[SemanticsActions.ScrollToIndex].action!!(23))
            settle()
            val id = list().id
            val offset = list().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue(offset > 0f)
            scene.click(scene.button("聊天"))
            settle()
            scene.click(scene.button("会话列表"))
            settle()
            assertEquals(id, list().id)
            assertEquals(offset, list().config[SemanticsProperties.VerticalScrollAxisRange].value())
            search("记录41")
            settle()
            assertTrue(scene.label("记录41").boundsInRoot.width > 0)
            search("")
            scene.frame()
            assertEquals(3, list().children.size)
            scene.frame()
            assertEquals(6, list().children.size)
            scene.frame()
            assertTrue(list().children.size > 6)
            assertEquals(0f, list().config[SemanticsProperties.VerticalScrollAxisRange].value())
        }
    }

    @Test
    fun openingSessionDismissesTheSessionList() {
        val state = AppState(false)
        state.showNav = false
        val chat = state.createChat(state.current.role, "历史会话", "", state.current.branches)
        state.chats.add(chat)
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            repeat(4) { scene.frame() }
            scene.click(scene.button("打开会话侧边栏"))
            repeat(30) { scene.frame() }
            scene.click(scene.label("查看全部"))
            repeat(30) { scene.frame() }
            assertEquals(Tab.Sessions, state.tab)
            runBlocking { state.open(chat) }
            repeat(24) { scene.frame() }
            assertSame(chat, state.current)
            assertEquals(Tab.Chat, state.tab)
            assertTrue(scene.nodes().none {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("返回聊天") == true
            })
        }
    }

    @Test
    fun detailSlidesInFromIdleAndStaysUntilExitFinishes() {
        var page by mutableStateOf<String?>(null)
        ImageComposeScene(360, 240) { DetailOverlay(page) { Text(it) } }.use { scene ->
            scene.frame()
            page = "详情"
            repeat(4) { scene.frame() }
            assertTrue(scene.label("详情").positionInRoot.x > 0)
            repeat(18) { scene.frame() }
            assertEquals(0f, scene.label("详情").positionInRoot.x)
            page = null
            repeat(4) { scene.frame() }
            assertTrue(scene.label("详情").positionInRoot.x > 0)
            repeat(18) { scene.frame() }
            assertTrue(scene.nodes().none { SemanticsProperties.Text in it.config })
        }
    }

    @Test
    fun togglingNavigationKeepsTheDisplaySettingsOpen() {
        val state = AppState(false)
        state.tab = Tab.Settings
        state.panel = Panel.Display
        val back = object : NavigationEventInput() {
            fun press() = dispatchOnBackCompleted()
        }
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
        }
        ImageComposeScene(360, 780) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) { AppContent(state, false) {} }
        }.use { scene ->
            repeat(5) { scene.frame() }
            for (visible in listOf(false, true, false)) {
                state.showNav = visible
                repeat(30) { scene.frame() }
                assertEquals(Tab.Settings, state.tab)
                assertEquals(Panel.Display, state.panel)
                assertTrue(scene.label("显示底部导航").boundsInRoot.width > 0)
            }
            back.press()
            repeat(30) { scene.frame() }
            assertNull(state.panel)
            assertEquals(Tab.Settings, state.tab)
            assertTrue(scene.button("返回聊天").boundsInRoot.width > 0)
            back.press()
            assertEquals(Tab.Chat, state.tab)
        }
        owner.navigationEventDispatcher.dispose()
    }

    @Test
    fun longChatTitleStaysBetweenTheHeaderActionsAndBlankInputOffersContinuation() {
        val state = AppState(showWelcome = false)
        val title = "西岸钟楼最后一位守钟人 · 阿岚"
        state.current.role = CharacterRole("harbor", title)
        ImageComposeScene(660, 1640, density = Density(2f, 1.3f)) {
            CompositionLocalProvider(LocalCompactLayout provides true) { ChatScreen(state, {}, {}) }
        }.use { scene ->
            scene.frame()
            val menu = scene.button("打开会话侧边栏").boundsInRoot
            val role = scene.nodes().single { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
                !text.isNullOrEmpty() && title.startsWith(text) && node.boundsInRoot.center.y in menu.top..menu.bottom
            }.boundsInRoot
            assertTrue(role.left >= menu.right)
            assertTrue(role.right <= scene.button("提示词预览").boundsInRoot.left)

            val continuation = scene.button("继续")
            assertFalse(SemanticsProperties.Disabled in continuation.config)
            assertEquals(96f, continuation.boundsInRoot.width)
            state.current.draft = "   "
            scene.frame()
            assertFalse(SemanticsProperties.Disabled in scene.button("继续").config)
            state.current.draft = "继续看看。"
            scene.frame()
            assertFalse(SemanticsProperties.Disabled in scene.button("发送").config)
        }
    }

    @Test
    fun composerDisablesSendUntilReady() {
        val chat = AppState(showWelcome = false).current
        chat.draft = "继续看看。"
        ImageComposeScene(330, 120) {
            MessageComposer(chat, false, false, rememberCoroutineScope(), null) {}
        }.use { scene ->
            scene.frame()
            assertTrue(SemanticsProperties.Disabled in scene.button("发送").config)
        }
    }

    @Test
    fun narrowSessionSearchKeepsFilterAndFocusAfterClearing() {
        val state = AppState(showWelcome = false)
        val role = CharacterRole("harbor", "西岸钟楼最后一位守钟人 · 阿岚")
        state.current.role = role
        state.filter = role
        state.search = "笔记"
        ImageComposeScene(264, 660, density = Density(1f, 1.3f)) {
            CompositionLocalProvider(LocalCompactLayout provides true) { SessionList(state, rememberLazyListState()) }
        }.use { scene ->
            scene.frame()
            fun field() = scene.nodes().single { SemanticsActions.SetText in it.config }
            assertTrue(scene.label(role.title).boundsInRoot.top >= field().boundsInRoot.bottom)
            scene.click(scene.button("清空搜索会话"))
            assertEquals("", state.search)
            assertEquals(role, state.filter)
            assertTrue(field().config[SemanticsProperties.Focused])
            assertTrue(scene.nodes().none { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("清空搜索会话") == true })
        }
    }

    @Test
    fun narrowSettingsLinkUsesTwoRowsForTheFullLabelAndValue() {
        val value = "夜航群岛 · 叙事场景与角色扮演"
        ImageComposeScene(330, 100, density = Density(1f, 1.3f)) {
            SettingsLink("提示词预设", value, AppIcons.Sliders) {}
        }.use { scene ->
            scene.frame()
            val label = scene.label("提示词预设").boundsInRoot
            assertTrue(scene.label(value).boundsInRoot.top >= label.bottom)
            assertTrue(label.width > 100f)
        }
    }

    @Test
    fun libraryTabsKeepBothInsetsWhenSwitchingBetweenEnds() {
        val labels = listOf("角色", "世界书", "我的身份", "正则", "我的插件")
        ImageComposeScene(330, 90, density = Density(1f, 1.3f)) {
            UnderlineTabs(labels, rememberTabPagerState(labels.size), edgePadding = 20.dp)
        }.use { scene ->
            repeat(3) { scene.frame() }
            val first = scene.label(labels.first())
            assertTrue(first.boundsInRoot.left >= 20f)
            scene.click(scene.label(labels.last()))
            repeat(42) { scene.frame() }
            val last = scene.label(labels.last())
            assertTrue(last.config[SemanticsProperties.Selected])
            assertEquals(310f, last.boundsInRoot.right)
            assertTrue(scene.label(labels.first()).config[SemanticsActions.RequestFocus].action!!())
            repeat(30) { scene.frame() }
            scene.click(scene.label(labels.first()))
            repeat(42) { scene.frame() }
            assertTrue(scene.label(labels.first()).config[SemanticsProperties.Selected])
            assertTrue(scene.label(labels.first()).boundsInRoot.left >= 20f)
        }
    }
}
