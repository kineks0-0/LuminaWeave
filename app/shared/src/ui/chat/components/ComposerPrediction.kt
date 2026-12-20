package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import io.github.kineks0_0.luminaweave.domain.library.PredictionTiming
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

private val TextFieldValue.atEnd get() = composition == null && selection == TextRange(text.length)

private const val DoubleSpaceMillis = 700L

internal class ComposerPrediction {
    var suffix by mutableStateOf("")
    var pendingSpace by mutableStateOf(false)
        private set

    fun edit(before: TextFieldValue, after: TextFieldValue): TextFieldValue {
        if (before == after) return after
        if (suffix.isNotEmpty() && before.atEnd && after.atEnd) {
            val space = after.text == before.text + " "
            // 部分软键盘会把连按的两个空格替换成句号。
            val prefix = if (pendingSpace) before.text.removeSuffix(" ") else before.text
            val autoPeriod = pendingSpace && (after.text == "$prefix. " || after.text == "$prefix。")
            if (autoPeriod || space && (prefix.isEmpty() || pendingSpace)) {
                val filled = prefix + suffix
                clear()
                return TextFieldValue(filled, TextRange(filled.length))
            }
            if (space) {
                pendingSpace = true
                return after
            }
        }
        clear()
        return after
    }

    fun clear() {
        suffix = ""
        pendingSpace = false
    }
}

@Composable
internal fun rememberPrediction(
    chat: Conversation, field: TextFieldValue, ready: Boolean, focused: Boolean, scope: CoroutineScope
): ComposerPrediction {
    val library = chat.library
    val empty = field.text.isEmpty()
    val timing = library.predictionTiming
    val enabled = ready && chat.historyLoaded && !chat.busy && field.atEnd && when {
        empty -> library.predictReply && !chat.active.awaitingFirstChunk
        else -> library.predictSuffix && focused && field.text.isNotBlank()
    }
    val last = if (enabled) chat.messages.lastOrNull() else null
    val model = library.predictionModel ?: library.models[chat.id]
    val prediction = remember(enabled, empty, last, model, chat.historyPosition) { ComposerPrediction() }
    var wasEmpty by remember(chat.active, chat.historyPosition, ready, timing, model) {
        mutableStateOf<Boolean?>(null)
    }
    val proactive = empty && timing == PredictionTiming.Active
    LaunchedEffect(prediction, field.text, library.predictionDelay, timing, proactive && focused) {
        val request = when (timing) {
            PredictionTiming.Reply -> false
            PredictionTiming.Session -> wasEmpty == null
            PredictionTiming.Active -> wasEmpty != true || focused
        }
        wasEmpty = empty
        if (!enabled) return@LaunchedEffect
        if (!empty) {
            val wait = library.predictionDelay.toLong()
            if (prediction.pendingSpace) {
                delay(DoubleSpaceMillis)
                prediction.clear()
                delay((wait - DoubleSpaceMillis).coerceAtLeast(0))
            } else {
                prediction.clear()
                delay(wait)
            }
        }
        prediction.suffix = chat.predict(field.text, scope, request)
    }
    return prediction
}

// 光标和选区只能落在草稿内，提示文本不交给输入法。
internal fun predictionText(suffix: String, color: Color) = VisualTransformation { text ->
    val display = buildAnnotatedString {
        append(text)
        withStyle(SpanStyle(color = color)) { append(suffix) }
    }
    TransformedText(display, object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = offset
        override fun transformedToOriginal(offset: Int) = offset.coerceAtMost(text.length)
    })
}
