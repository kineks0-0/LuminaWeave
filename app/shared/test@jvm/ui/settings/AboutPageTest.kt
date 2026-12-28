package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.UpdateChecker
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.update.Release
import io.github.kineks0_0.luminaweave.ui.AppContent
import kotlin.test.*

class AboutPageTest {
    @Test
    fun updateDialogRendersMarkdown() {
        val release = Release("v0.2.0", "## 新功能\n\n- **表格**\n- [使用说明](https://example.com)", "2026-12-20")
        val updates = UpdateChecker(null)
        ImageComposeScene(360, 640) { UpdateDialog(updates, release) }.use { scene ->
            val expected = listOf("新功能", "表格", "使用说明", release.date, "前往下载", "忽略此版本", "稍后提醒")
            var labels = emptyList<String>()
            for (frame in 0..100) {
                scene.render(frame * 16_666_667L).close()
                labels = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text.trim() }
                if (labels.containsAll(expected)) break
                Thread.sleep(10)
            }
            assertTrue(labels.containsAll(expected), labels.toString())
        }
    }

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
                .filter { it.positionInRoot.x + it.size.width > 0 }
                .single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }
            settle()
            assertTrue(node("关于").config[SemanticsActions.OnClick].action!!())
            settle()
            assertEquals(Panel.About, state.panel)
            node("LuminaWeave")
            node("检查更新")
            assertTrue(node("自动检查更新").config[SemanticsActions.OnClick].action!!())
            assertTrue(node("接收预发布版本").config[SemanticsActions.OnClick].action!!())
            assertFalse(state.updates.preferences.automatic)
            assertTrue(state.updates.preferences.prereleases)
            node("项目主页")
            node("开源许可证")
            assertTrue(node("返回").config[SemanticsActions.OnClick].action!!())
            settle()
            assertNull(state.panel)
            assertEquals(Tab.Settings, state.tab)
        }
    }
}
