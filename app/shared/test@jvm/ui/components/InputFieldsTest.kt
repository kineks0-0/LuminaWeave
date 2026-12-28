package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.use
import kotlin.test.*

class InputFieldsTest {
    @Test
    fun draftTracksTypingUndoAndExternalChanges() {
        val draft = mutableStateOf("海边")
        lateinit var input: BoundInput
        ImageComposeScene(360, 120) {
            input = rememberInputState(draft.value) { draft.value = it }
            BasicTextField(input.state, inputTransformation = input)
        }.use { scene ->
            var frame = 0L
            fun settle() = repeat(3) { scene.render(frame++ * 16_666_667L).close() }
            settle()
            val field = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                .single { SemanticsActions.InsertTextAtCursor in it.config }.config
            assertTrue(field[SemanticsActions.InsertTextAtCursor].action!!(AnnotatedString("去")))
            assertEquals("去海边", draft.value)
            settle()
            assertEquals(TextRange(1), input.state.selection)
            input.state.undoState.undo()
            settle()
            assertEquals("海边", draft.value)
            input.state.undoState.redo()
            settle()
            assertEquals("去海边", draft.value)
            draft.value = ""
            settle()
            assertEquals("", input.state.text.toString())
            assertEquals(TextRange.Zero, input.state.selection)
        }
    }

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
