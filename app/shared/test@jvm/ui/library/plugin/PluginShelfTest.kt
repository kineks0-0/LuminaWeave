package io.github.kineks0_0.luminaweave.ui.library.plugin

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class PluginShelfTest {
    @Test
    fun ordinaryModeShowsZipImportAndBuiltInSettings() = runBlocking {
        val state = AppState(showWelcome = false)
        state.restore()
        assertFalse(state.developerMode)
        ImageComposeScene(440, 740) { PluginShelf(state) }.use { scene ->
            var time = 0L
            fun settle() = repeat(20) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun label(text: String) = nodes().singleOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { item -> item.text == text } == true
            }
            fun toggle(name: String) = nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name)
            }.config

            fun subtitle(name: String) = assertNotNull(label(name)).config[SemanticsProperties.Text].last().text

            settle()
            assertNotNull(label("从 ZIP 安装插件"))
            val shelf = state.plugins.installed.single { it.name == "角色书架" }
            val tavern = assertNotNull(state.plugins.frontend)
            assertEquals("内置Kotlin·${shelf.version}", subtitle(shelf.name))
            assertEquals("内置JS·${tavern.version}", subtitle(tavern.name))
            assertEquals(ToggleableState.On, toggle("酒馆兼容")[SemanticsProperties.ToggleableState])
            for (name in listOf("角色书架", "剧情阅读")) {
                assertEquals(ToggleableState.Off, toggle(name)[SemanticsProperties.ToggleableState])
            }
            assertTrue(toggle("角色书架")[SemanticsActions.OnClick].action!!())
            settle()
            assertEquals(ToggleableState.On, toggle("角色书架")[SemanticsProperties.ToggleableState])
            assertNull(state.plugins.selected())
            assertTrue(assertNotNull(label("角色书架")).config[SemanticsActions.OnClick].action!!())
            settle()
            assertNotNull(label("设为应用首页"))
            assertNull(label("卸载"))
            assertNull(label("权限管理"))
        }
    }
}
