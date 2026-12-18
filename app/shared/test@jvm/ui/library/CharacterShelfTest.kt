package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.sessions.SessionList
import kotlin.test.*

class CharacterShelfTest {
    private var time = 0L

    private fun ImageComposeScene.frames(count: Int = 1) = repeat(count) {
        time += 16_666_667L
        render(time).close()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)

    private fun ImageComposeScene.row(title: String) = nodes().single {
        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true
    }.boundsInRoot

    @Test
    fun roleWithLongBioHasSameBoundsAsSessionRow() {
        val state = AppState(showWelcome = false)
        val title = Role.Assistant.title
        val session = ImageComposeScene(400, 700) { SessionList(state, rememberLazyListState()) }.use {
            it.frames()
            it.row(title)
        }
        ImageComposeScene(400, 700) { Library(state) }.use {
            it.frames()
            val role = it.row(title)
            assertEquals(session.left, role.left)
            assertEquals(session.size, role.size)
        }
    }

    @Test
    fun returningFromAnotherTabKeepsTheVisibleRoleRows() {
        val state = AppState(showWelcome = false)
        state.library.roles.addAll(List(24) { Role("extra$it", "测试角色$it") })
        val title = state.library.roles[10].title
        ImageComposeScene(440, 650) { Library(state) }.use { scene ->
            scene.frames()
            val list = scene.nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            list.config[SemanticsActions.ScrollToIndex].action!!(10)
            scene.frames(4)
            val initial = scene.row(title)
            fun select(label: String) {
                val tab = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
                }
                tab.config[SemanticsActions.OnClick].action!!()
                scene.frames(20)
            }
            select("我的插件")
            assertTrue(scene.nodes().none { it.id == list.id && !it.boundsInRoot.isEmpty })
            select("世界书")
            select("角色")
            assertTrue(scene.nodes().any { it.id == list.id })
            assertEquals(initial, scene.row(title))
        }
    }

    @Test
    fun layoutSwitchKeepsScrolledRoleVisibleAcrossQuickReversals() {
        val state = AppState(showWelcome = false)
        state.library.roles.addAll(List(24) { Role("extra$it", "测试角色$it") })
        val title = state.library.roles[10].title
        ImageComposeScene(440, 650) { Library(state) }.use { scene ->
            scene.frames()
            val list = scene.nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            list.config[SemanticsActions.ScrollToIndex].action!!(10)
            scene.frames(4)
            val initial = scene.row(title)
            fun toggle() {
                val button = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { label -> label.startsWith("切换到") } == true
                }
                button.config[SemanticsActions.OnClick].action!!()
            }
            toggle()
            scene.frames(20)
            assertTrue(scene.row(title).width < initial.width)
            repeat(3) {
                toggle()
                scene.frames(4)
            }
            scene.frames(20)
            assertFalse(state.roleGrid)
            assertEquals(initial, scene.row(title))
        }
    }
}
