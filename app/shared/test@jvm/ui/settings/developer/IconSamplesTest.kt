package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.resources.*
import io.github.kineks0_0.luminaweave.ui.theme.AppIcons
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.vectorResource
import kotlin.test.*

class IconSamplesTest {
    @Test
    fun startupIconsMatchComposeResourcesAtDifferentDensities() {
        runBlocking { AppIcons.preload(Density(3f)) }
        ImageComposeScene(330, 760, density = Density(1f)) {
            for (icon in listOf(AppIcons.Chat, AppIcons.Menu, AppIcons.Send, AppIcons.Search)) {
                assertEquals(vectorResource(icon), AppIcons.vector(icon))
            }
        }.use { it.render(0L).close() }
    }

    @Test
    fun everySharedIconHasOneNamedPreview() {
        val icons = AppIcons.interfaceIcons + AppIcons.brands
        val assets = Res.allDrawableResources - "roles"
        assertEquals(assets.values.toSet(), icons.map { it.second }.toSet())
        assertEquals(assets.size, icons.size)
        assertTrue(icons.none { it.first in assets.keys })
    }

    @Test
    fun iconTabShowsBothGroupsAndSwitchesSize() {
        ImageComposeScene(330, 760, density = Density(1f, fontScale = 1.3f)) { DesignSystemPage {} }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun node(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                .single { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label }
            settle()
            assertTrue(node("图标").config[SemanticsActions.OnClick].action!!())
            settle()
            assertTrue(node("图标").config[SemanticsProperties.Selected])
            assertTrue(node("24").config[SemanticsProperties.Selected])
            assertTrue(node("16").config[SemanticsActions.OnClick].action!!())
            settle()
            assertTrue(node("16").config[SemanticsProperties.Selected])
            for ((label, _) in AppIcons.interfaceIcons + AppIcons.brands) node(label)
        }
    }
}
