package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.plugin.OpenUILevel
import io.github.kineks0_0.luminaweave.domain.plugin.openUILevel
import io.github.kineks0_0.luminaweave.ui.library.plugin.OpenUISettings
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*

class OpenUISettingsTest {
    @Test fun onlyConditionalLevelsShowTheJudge() {
        val state = AppState(false)
        val storage = state.plugins.native.storage("luminaweave.openui")
        ImageComposeScene(320, 440) {
            LuminaTheme(dark = false) { Column { OpenUISettings(state, storage) } }
        }.use { scene ->
            var frame = 0L
            fun settle() = repeat(5) {
                Snapshot.sendApplyNotifications()
                scene.render(frame++ * 100_000_000L).close()
            }
            fun find(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
            settle()
            assertTrue(assertNotNull(find("按需")).config[SemanticsProperties.Selected])
            for (level in OpenUILevel.entries) {
                val node = assertNotNull(find(level.label))
                assertTrue(node.boundsInRoot.right <= 320)
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
                settle()
                assertEquals(level, storage.openUILevel)
                assertEquals(level == OpenUILevel.Auto || level == OpenUILevel.Prefer, find("判断模型") != null)
            }
        }
    }
}
