package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import io.github.kineks0_0.luminaweave.plugins.Galgame
import io.github.kineks0_0.luminaweave.sdk.Dialogue
import kotlin.test.*

class NativePluginUiTest {
    @Test fun additionalChoicesWrapAndRemainClickable() {
        val line = Dialogue(1, "到门口了", """{"choices":["敲门","等候","转身离开"]}""", false)
        var selected = ""
        ImageComposeScene(360, 640) { Galgame.Reply(line, {}) { selected = it } }.use { scene ->
            scene.render(0).close()
            val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            fun choice(text: String) = nodes.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
            }
            val third = choice("转身离开")
            assertTrue(third.boundsInRoot.top >= choice("敲门").boundsInRoot.bottom)
            third.config[SemanticsActions.OnClick].action!!()
            assertEquals("转身离开", selected)
        }
    }

    @Test fun formatEntryOpensOnceAndSettingsAreScopedToPreset() {
        val state = AppState(false)
        val preset = state.library.preset(0)
        ImageComposeScene(390, 840) { PresetPage(state) }.use { scene ->
            var frame = 0L
            fun buttons(label: String): List<SemanticsNode> {
                repeat(8) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.filter {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
            }
            buttons("回复格式要求").single().config[SemanticsActions.OnClick].action!!()
            assertEquals(1, buttons("当前会话预览").size)
            buttons("独立请求").first().config[SemanticsActions.OnClick].action!!()
            assertEquals(OutputMode.Independent, state.plugins.native.mode(Galgame.id, preset.id))
            assertEquals(OutputMode.Main, state.plugins.native.mode(Galgame.id, "other"))
            assertEquals(1, buttons("独立模型").size)
        }
    }
}
