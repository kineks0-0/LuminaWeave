package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.library.Library
import io.github.kineks0_0.luminaweave.ui.theme.PageInset
import io.github.kineks0_0.luminaweave.ui.theme.TransitionMillis
import kotlin.test.*

class TabPagerTest {
    private val tabs = listOf("角色", "世界书", "我的身份", "我的插件")
    private val frameNanos = 16_666_667L
    private var time = 0L

    private fun ImageComposeScene.frame() {
        time += frameNanos
        render(time).close()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)

    private fun SemanticsNode.hasText(label: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true

    private fun List<SemanticsNode>.selectedTab(): String = single {
        it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
            it.config.getOrNull(SemanticsProperties.Selected) == true
    }.config[SemanticsProperties.Text].single().text

    private fun ImageComposeScene.clickTab(label: String) {
        val tab = nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && it.hasText(label) }
        val at = tab.boundsInRoot.center
        sendPointerEvent(PointerEventType.Press, at, timeMillis = time / 1_000_000, type = PointerType.Mouse,
            buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        frame()
        sendPointerEvent(PointerEventType.Release, at, timeMillis = time / 1_000_000, type = PointerType.Mouse,
            buttons = PointerButtons(), button = PointerButton.Primary)
    }

    private fun withTabs(check: (ImageComposeScene, TabPagerState, Set<Int>) -> Unit) {
        val composed = mutableSetOf<Int>()
        lateinit var state: TabPagerState
        ImageComposeScene(440, 240) {
            state = rememberTabPagerState(tabs.size)
            Column {
                UnderlineTabs(tabs, state, edgePadding = PageInset)
                TabPager(state, Modifier.fillMaxSize()) { index ->
                    composed += index
                    Box(Modifier.fillMaxSize())
                }
            }
        }.use { scene ->
            scene.frame()
            check(scene, state, composed)
        }
    }

    @Test
    fun clickingThirdLibraryTabDuringSecondTabSlideKeepsThirdPageSelected() {
        withTabs { scene, state, _ ->
            scene.clickTab("世界书")
            repeat(4) { scene.frame() }
            assertTrue(state.position.value in 0.01f..0.99f)
            scene.clickTab("我的身份")
            repeat(18) {
                val previous = state.position.value
                scene.frame()
                assertTrue(state.position.value >= previous)
            }
            repeat(36) {
                scene.frame()
                assertEquals(2, state.settledPage)
                assertEquals(2, state.pager.layoutInfo.visiblePagesInfo.single().key)
            }
        }
    }

    @Test
    fun jumpSkipsIntermediatePagesEvenOnTheLastFrame() {
        withTabs { scene, state, composed ->
            scene.clickTab("我的插件")
            repeat(18) { scene.frame() }
            assertEquals(3, state.settledPage)
            assertEquals(setOf(0, 3), composed)
        }
    }

    @Test
    fun interruptedJumpMovesDirectlyFromVisiblePositionToLatestTab() {
        for ((delay, target) in listOf(3 to 2, 7 to 1, 6 to 0)) {
            withTabs { scene, state, composed ->
                scene.clickTab("我的插件")
                repeat(delay) { scene.frame() }
                scene.clickTab(tabs[target])
                val start = state.position.value
                assertTrue(start > 0f && start < 3f)
                scene.frame()
                assertEquals(start, state.position.value, .001f)
                repeat(16) {
                    val previous = state.position.value
                    scene.frame()
                    assertTrue(state.position.value in minOf(previous, target.toFloat())..maxOf(previous, target.toFloat()))
                }
                assertEquals(target, state.settledPage)
                assertEquals(setOf(0, 3, target), composed)
            }
        }
    }

    @Test
    fun libraryKeepsIdentityTabToolbarAndContentAfterRapidClicks() {
        for (delay in listOf(2, 6, 11)) {
            checkIdentityPage("世界书 → 我的身份，间隔 $delay 帧") {
                clickTab("世界书")
                repeat(delay) { frame() }
                clickTab("我的身份")
            }
        }
    }

    @Test
    fun libraryUsesLastClickDuringJumpToPlugins() {
        checkIdentityPage("我的插件 → 世界书 → 我的身份") {
            clickTab("我的插件")
            repeat(3) { frame() }
            clickTab("世界书")
            repeat(2) { frame() }
            clickTab("我的身份")
        }
    }

    private fun checkIdentityPage(sequence: String, clicks: ImageComposeScene.() -> Unit) {
        val app = sampleState().apply { tab = Tab.Library }
        ImageComposeScene(440, 820) { Library(app) }.use { scene ->
            scene.frame()
            assertEquals("角色", scene.nodes().selectedTab())
            scene.clicks()
            val lastClick = time
            // 最后一次点击只需一段动画，留两帧给首次绘制和布局落定。
            val deadline = lastClick + TransitionMillis * 1_000_000L + 2 * frameNanos
            var reached = false
            while (time < deadline + 1_000_000_000L) {
                scene.frame()
                val nodes = scene.nodes()
                val selected = nodes.selectedTab()
                val context = "$sequence，最后一次点击后 ${(time - lastClick) / 1_000_000} ms"
                if (reached || time >= deadline) assertEquals("我的身份", selected, context)
                reached = selected == "我的身份"
                if (time < deadline) continue
                assertTrue(nodes.any { it.hasText("新会话默认身份") && !it.boundsInRoot.isEmpty }, "$context，身份内容不可见")
                assertTrue(nodes.any {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("新建身份") == true &&
                        !it.boundsInRoot.isEmpty
                }, "$context，新建身份按钮不可见")
            }
        }
    }
}
