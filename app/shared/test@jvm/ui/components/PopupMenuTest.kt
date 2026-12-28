package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlin.test.*

class PopupMenuTest {
    @Test
    fun moreIconStaysCenteredAtLargeFontScale() {
        ImageComposeScene(100, 100, density = Density(1f, fontScale = 1.5f)) {
            Box { MoreButton("更多操作") {} }
        }.use { scene ->
            scene.render(0L).close()
            val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            val button = nodes.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
            val icon = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("更多操作") }
            assertEquals(24f, icon.boundsInRoot.width)
            assertEquals(button.boundsInRoot.center, icon.boundsInRoot.center)
        }
    }

    @Test
    fun moreMenuOverlapsTheButtonWhenOpeningDownOrUp() {
        for (top in listOf(12, 580)) {
            ImageComposeScene(440, 640) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.offset(320.dp, top.dp)) {
                        MoreButton("更多操作") {}
                        PopupMenu(true, {}, overIcon = true) {
                            ActionItem("编辑") {}
                            ActionItem("复制") {}
                        }
                    }
                }
            }.use { scene ->
                repeat(24) { scene.render(it * 16_666_667L).close() }
                val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                val button = nodes.single { SemanticsProperties.ContentDescription in it.config }.boundsInWindow
                val menu = nodes.single { SemanticsProperties.VerticalScrollAxisRange in it.config }.boundsInWindow
                assertEquals(button.right, menu.right)
                assertTrue(menu.contains(button.center), "button=$button, menu=$menu")
            }
        }
    }

    @Test
    fun togglesStayOpenWhileOptionsAndActionsDismiss() {
        var open by mutableStateOf(true)
        var checked by mutableStateOf(false)
        var selected = false
        var actions = 0
        ImageComposeScene(360, 640) {
            Box {
                PopupMenu(open, { open = false }) {
                    Toggle("显示", checked) { checked = it }
                    Option("默认", selected) { selected = true }
                    ActionItem("编辑", enabled = false) { fail("禁用操作被触发") }
                    ActionItem("确定") { actions++ }
                }
            }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun item(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label }.config

            settle()
            assertTrue(SemanticsProperties.Disabled in item("编辑"))
            assertTrue(item("显示")[SemanticsActions.OnClick].action!!())
            settle()
            assertTrue(open)
            assertEquals(ToggleableState.On, item("显示")[SemanticsProperties.ToggleableState])
            assertTrue(item("默认")[SemanticsActions.OnClick].action!!())
            assertTrue(selected)
            assertFalse(open)
            settle()
            open = true
            settle()
            assertTrue(item("默认")[SemanticsProperties.Selected])
            assertTrue(item("确定")[SemanticsActions.OnClick].action!!())
            assertEquals(1, actions)
            assertFalse(open)
        }
    }
}
