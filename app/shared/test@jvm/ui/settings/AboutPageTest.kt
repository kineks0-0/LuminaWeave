package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.AppContent
import kotlin.test.*

class AboutPageTest {
    @Test
    fun openFromSettingsAndReturn() {
        val state = AppState(false).apply { tab = Tab.Settings }
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun node(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            settle()
            node("关于").config[SemanticsActions.OnClick].action!!()
            settle()
            assertEquals(Panel.About, state.panel)
            node("LuminaWeave")
            node("检查更新")
            node("自动检查更新").config[SemanticsActions.OnClick].action!!()
            node("接收预发布版本").config[SemanticsActions.OnClick].action!!()
            assertFalse(state.updates.preferences.automatic)
            assertTrue(state.updates.preferences.prereleases)
            node("项目主页")
            node("开源许可证")
            node("返回").config[SemanticsActions.OnClick].action!!()
            settle()
            assertNull(state.panel)
            assertEquals(Tab.Settings, state.tab)
        }
    }
}
