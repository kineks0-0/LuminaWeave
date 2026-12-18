package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import kotlin.test.*

class InputFieldsTest {
    @Test
    fun longTextScrollsInsideFieldWithoutTruncation() {
        val text = "a\n".repeat(16000)
        var height = 0
        ImageComposeScene(360, 640) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppTextField(text, {}, Modifier.onSizeChanged { height = it.height })
            }
        }.use { scene ->
            scene.render(0L).close()
            assertTrue(height in 1..640)
            val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            assertEquals(text, nodes.single { SemanticsProperties.EditableText in it.config }
                .config[SemanticsProperties.EditableText].text)
        }
    }
}
