package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.Role as CharacterRole
import io.github.kineks0_0.luminaweave.ui.AppContent
import io.github.kineks0_0.luminaweave.ui.chat.ChatScreen
import io.github.kineks0_0.luminaweave.ui.sessions.SessionList
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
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
    fun longChatTitleStaysBetweenTheHeaderActionsAndComposerHasARealDisabledState() {
        val state = AppState(showWelcome = false)
        val title = "西岸钟楼最后一位守钟人 · 阿岚"
        state.current.role = CharacterRole("harbor", title)
        ImageComposeScene(660, 1640, density = Density(2f, 1.3f)) {
            CompositionLocalProvider(LocalCompactLayout provides true) { ChatScreen(state, {}, {}) }
        }.use { scene ->
            scene.frame()
            val role = scene.label(title).boundsInRoot
            assertTrue(role.left >= scene.button("打开会话侧边栏").boundsInRoot.right)
            assertTrue(role.right <= scene.button("提示词预览").boundsInRoot.left)

            val send = scene.button("发送")
            assertTrue(SemanticsProperties.Disabled in send.config)
            assertEquals(96f, send.boundsInRoot.width)
            state.current.draft = "   "
            scene.frame()
            assertTrue(SemanticsProperties.Disabled in scene.button("发送").config)
            state.current.draft = "继续看看。"
            scene.frame()
            assertFalse(SemanticsProperties.Disabled in scene.button("发送").config)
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
            scene.label(labels.first()).config[SemanticsActions.RequestFocus].action!!()
            repeat(30) { scene.frame() }
            scene.click(scene.label(labels.first()))
            repeat(42) { scene.frame() }
            assertTrue(scene.label(labels.first()).config[SemanticsProperties.Selected])
            assertTrue(scene.label(labels.first()).boundsInRoot.left >= 20f)
        }
    }
}
