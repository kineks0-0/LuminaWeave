package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextRange
import io.github.kineks0_0.luminaweave.ui.theme.*

// 返回和发送可能发生在下一帧之前，用户输入要同步写回草稿。
internal class BoundInput(value: String, selection: TextRange, private val change: (String) -> Unit) : InputTransformation {
    val state = TextFieldState(value, selection)
    private var current = value

    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount > 0) publish(asCharSequence().toString())
    }

    private fun publish(text: String) {
        if (text == current) return
        current = text
        change(text)
    }

    fun sync(value: String) {
        if (value != current) {
            current = value
            state.setTextAndPlaceCursorAtEnd(value)
        } else {
            // 撤销和重做会直接修改 TextFieldState，跳过输入转换。
            publish(state.text.toString())
        }
    }
}

@Composable
internal fun rememberInputState(value: String, selection: TextRange = TextRange.Zero, change: (String) -> Unit): BoundInput {
    val onChange by rememberUpdatedState(change)
    val input = remember { BoundInput(value, selection) { onChange(it) } }
    if (!input.state.text.contentEquals(value)) SideEffect { input.sync(value) }
    return input
}

@Composable
internal fun AppTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null, leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null, suffix: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false, minLines: Int = 1, maxLines: Int = 12, readOnly: Boolean = false
) {
    TextField(
        value, onValueChange, modifier, enabled = enabled, readOnly = readOnly, label = label, placeholder = placeholder,
        leadingIcon = leadingIcon, trailingIcon = trailingIcon, suffix = suffix, isError = isError,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        singleLine = singleLine, minLines = minLines, maxLines = if (singleLine) 1 else maxLines,
        shape = RoundedCornerShape(if (singleLine) PanelRadius else EditorRadius),
        colors = inputColors()
    )
}

@Composable
internal fun inputColors() = TextFieldDefaults.colors(
    unfocusedContainerColor = Quiet, focusedContainerColor = Soft,
    disabledContainerColor = Quiet, errorContainerColor = Quiet,
    errorTextColor = MaterialTheme.colorScheme.error,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent
)

@Composable
internal fun Modifier.inputBackground(shape: Shape = RoundedCornerShape(EditorRadius)): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.hasFocus }.background(if (focused) Soft else Quiet, shape)
}
