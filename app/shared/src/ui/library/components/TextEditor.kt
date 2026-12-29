package io.github.kineks0_0.luminaweave.ui.library.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.rememberInputState
import io.github.kineks0_0.luminaweave.ui.theme.*

internal class TextFieldDraft(val title: String, val value: String, val hint: String = "", val apply: (String) -> Unit)

@Composable
internal fun FullTextEditor(field: TextFieldDraft, close: () -> Unit) {
    var text by remember { mutableStateOf(field.value) }
    AutoTextEditor(field.title, text, { text = it }, close, field.hint) {
        TextButton({ field.apply(text); close() }) { Text("完成", fontSize = RowTextStyle.fontSize) }
    }
}

@Composable
internal fun AutoTextEditor(
    title: String, text: String, change: (String) -> Unit, close: () -> Unit, hint: String = "", actions: @Composable () -> Unit
) {
    val focus = remember { FocusRequester() }
    DetailPage("编辑$title", close, actions, titleInset = TouchTarget) {
        val body = rememberInputState(text, change = change)
        BasicTextField(body.state, Modifier.fillMaxSize().padding(vertical = Spacing.Lg.size).inputBackground()
            .padding(Spacing.Lg.size).focusRequester(focus)
            .semantics { contentDescription = title },
            inputTransformation = body, cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle, decorator = { input ->
                Box {
                    if (text.isEmpty() && hint.isNotEmpty()) Text(hint, style = EditorTextStyle, color = Muted)
                    input()
                }
            })
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
