package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import kotlin.math.abs
import kotlin.test.*

class ChatHeaderTest {
    @Test fun truncatedNamesShareTheRemainingSpace() {
        val longRole = "直男好兄弟的白月光".repeat(3)
        val longModel = "DeepSeek Flash".repeat(4)
        val cases = listOf(longRole to "DeepSeek Flash", "阿岚" to longModel, longRole to longModel)
        for ((role, model) in cases) {
            val state = AppState(false)
            state.current.role = Role("role", role)
            state.library.items.add(LibraryItem("model", Kind.Model, model))
            state.library.models[state.current.id] = "model"
            ImageComposeScene(981, 760, density = Density(2f)) { ChatScreen(state, {}, {}) }.use { scene ->
                scene.render(0).close()
                val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                fun name(full: String) = nodes.single { node ->
                    val text = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
                    !text.isNullOrEmpty() && full.startsWith(text) && node.boundsInRoot.top < 100
                }
                val left = name(role)
                val right = name(model)
                val roleButton = left.parent!!.boundsInRoot
                val modelButton = right.parent!!.boundsInRoot
                val outerLeft = left.boundsInRoot.left - roleButton.left
                val outerRight = modelButton.right - right.boundsInRoot.right
                val innerLeft = roleButton.right - left.boundsInRoot.right
                val innerRight = right.boundsInRoot.left - modelButton.left
                assertTrue(innerLeft > 0f)
                assertTrue(abs(outerLeft - outerRight) <= 1f)
                assertEquals(innerLeft, innerRight)
                assertTrue(abs(outerLeft * .4f - innerLeft) <= 1f)
            }
        }
    }
}
