package io.github.kineks0_0.luminaweave.app.model

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.ui.library.worldbook.EntryEditor
import io.github.kineks0_0.luminaweave.ui.settings.Settings
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.test.*

class DecisionUiTest {
    @Test fun narrowSettingsAndTriggers() {
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
        for ((dark, seed) in listOf(false to 0, true to 0, false to 0xff915230.toInt())) {
            val state = sampleState()
            var editing by mutableStateOf(false)
            ImageComposeScene(320, 780) {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalCompactLayout provides true) {
                    LuminaTheme(dark, AppearanceSettings(seed = seed)) {
                        if (editing) EntryEditor(state, state.library.book("port"), 0, {}, { _, _ -> }, {})
                        else Settings(state)
                    }
                }
            }.use { scene ->
                var time = 0L
                fun settle() = repeat(28) {
                    time += 16_666_667L
                    scene.render(time).close()
                }
                fun find(label: String) = assertNotNull(scene.semanticsOwners.flatMap {
                    it.getAllSemanticsNodes(mergingEnabled = true)
                }.lastOrNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
                }, label)
                fun click(label: String) {
                    val node = find(label)
                    assertTrue(node.boundsInRoot.width > 0 && node.boundsInRoot.right <= 320)
                    assertTrue(node.config[SemanticsActions.OnClick].action!!())
                    settle()
                }
                settle()
                find("快速模型")
                click("判别模型")
                find("第三方插件")
                editing = true
                settle()
                click("触发")
                click("AI 条件")
                find("触发条件")
                find("前置关键词（可选）")
            }
        }
    }
}
