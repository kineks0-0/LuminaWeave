package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.sampleState
import kotlin.test.*

class DataTransferPageTest {
    @Test
    fun rowExpandsAndCheckboxChangesOnlyItsGroup() {
        val app = sampleState()
        ImageComposeScene(360, 780) { DataTransferPage(app) }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun label(text: String) = nodes().singleOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
            }
            fun checkbox() = nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("角色卡与头像") == true
            }
            fun click(node: SemanticsNode) {
                node.config[SemanticsActions.OnClick].action!!()
                settle()
            }
            settle()
            assertNull(label("阿岚"))
            click(label("角色卡与头像")!!)
            assertEquals(ToggleableState.On, checkbox().config[SemanticsProperties.ToggleableState])
            click(label("阿岚")!!)
            assertEquals(ToggleableState.Indeterminate, checkbox().config[SemanticsProperties.ToggleableState])
            click(label("角色卡与头像")!!)
            assertNull(label("阿岚"))
            click(checkbox())
            assertEquals(ToggleableState.On, checkbox().config[SemanticsProperties.ToggleableState])
            click(checkbox())
            assertEquals(ToggleableState.Off, checkbox().config[SemanticsProperties.ToggleableState])
            assertTrue(nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "7/7" } == true })
            click(label("全选")!!)
            click(label("取消全选")!!)
            assertTrue(label("导出")!!.config.contains(SemanticsProperties.Disabled))
        }
    }
}
