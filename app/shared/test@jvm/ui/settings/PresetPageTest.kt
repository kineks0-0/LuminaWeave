package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import kotlin.test.*

class PresetPageTest {
    @Test
    fun predictionNoticesRecoverOnlyTheSelectedOrder() {
        val app = AppState(showWelcome = false)
        val preset = app.current.preset
        val defaults = preset.defaults
        val disabled = defaults.replyBlocks.reversed().map { it.copy(enabled = false) }
        app.updatePreset(preset, defaults.copy(replyBlocks = disabled, suffixBlocks = emptyList()))
        app.predictReply(true)
        app.predictSuffix(true)
        ImageComposeScene(360, 780) { PredictionSettings(app) }.use { scene ->
            var time = 0L
            fun buttons(label: String): List<SemanticsNode> {
                repeat(4) { scene.render(time).close(); time += 16_666_667L }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.filter {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
            }
            assertEquals(2, buttons("恢复默认").size)
            buttons("启用提示词").single().config[SemanticsActions.OnClick].action!!()
            assertEquals(defaults.replyBlocks.reversed(), app.library.settingsFor(preset).replyBlocks)
            assertTrue(app.library.settingsFor(preset).suffixBlocks.isEmpty())
            buttons("恢复默认").single().config[SemanticsActions.OnClick].action!!()
            assertTrue(buttons("恢复默认").isEmpty())
            assertEquals(defaults.suffixBlocks, app.library.settingsFor(preset).suffixBlocks)
            assertTrue(app.library.predictReply && app.library.predictSuffix)
        }
    }

    @Test
    fun bothPredictionOrdersHaveTheirOwnEditor() {
        val app = AppState(showWelcome = false)
        ImageComposeScene(360, 780) { PresetPage(app) }.use { scene ->
            var frame = 0L
            fun node(label: String): SemanticsNode {
                repeat(32) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
            }
            node("输入预测").config[SemanticsActions.OnClick].action!!()
            node("整句预测指令")
            node("输入后预测").config[SemanticsActions.OnClick].action!!()
            node("草稿续写指令")
            node("预测输出要求")
        }
    }

    @Test
    fun changingDefaultKeepsTheEditorAndPendingUndo() {
        val app = AppState(showWelcome = false)
        ImageComposeScene(360, 780) { PresetPage(app) }.use { scene ->
            var time = 0L
            fun settle() = repeat(32) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun SemanticsNode.has(label: String) =
                config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                    config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            fun click(node: SemanticsNode) {
                node.config[SemanticsActions.OnClick].action!!()
                settle()
            }

            settle()
            val usage = "${app.chats.size} 个会话使用"
            assertFalse(nodes().any { it.has(usage) })
            click(nodes().first { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch })
            assertFalse(app.library.settingsFor(PromptPreset.Standard).worldBooks)
            click(nodes().single { it.has("标准") })
            assertTrue(nodes().any { it.has(usage) })
            click(nodes().single { it.has("管理预设 · 精简") })
            assertTrue(nodes().any { it.has("导出预设") })
            click(nodes().single { it.has("设为新会话默认") })
            assertEquals(PromptPreset.Light, app.library.preset(0))
            assertTrue(nodes().single { it.has(usage) }.config[SemanticsProperties.Selected])
            click(nodes().single { it.has(usage) })
            click(nodes().single { it.has("撤销") })
            assertTrue(app.library.settingsFor(PromptPreset.Standard).worldBooks)
            assertEquals(PromptPreset.Standard, app.current.preset)
        }
    }
}
