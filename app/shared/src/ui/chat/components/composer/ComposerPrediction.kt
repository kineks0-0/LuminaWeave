package io.github.kineks0_0.luminaweave.ui.chat.components.composer

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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

    fun transform(field: TextFieldState) = InputTransformation {
        if (suffix.isEmpty()) return@InputTransformation
        val before = TextFieldValue(originalText.toString(), originalSelection, field.composition)
        val after = TextFieldValue(asCharSequence().toString(), selection)
        val result = edit(before, after)
        if (result.text != after.text) {
            replace(0, length, result.text)
            placeCursorAtEnd()
        }
    }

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
    // 恢复脚本时后台正在解析同一份预设，首帧读取会等待它完成。
    if (!ready) return remember { ComposerPrediction() }
    val library = chat.library
    val model = library.fastId(chat.id, library.predictionModel) ?: return remember { ComposerPrediction() }
    val empty = field.text.isEmpty()
    val timing = library.predictionTiming
    val preset = chat.preset
    val settings = library.settingsFor(preset)
    val blocks = if (empty) settings.replyBlocks else settings.suffixBlocks
    val enabled = blocks.any { it.enabled && it.text.isNotBlank() } && chat.historyLoaded && !chat.busy && field.atEnd && when {
        empty -> library.predictReply && !chat.active.awaitingFirstChunk
        else -> library.predictSuffix && focused && field.text.isNotBlank()
    }
    val last = if (enabled) chat.messages.lastOrNull() else null
    val prediction = remember(enabled, empty, last, model, chat.historyPosition, preset.id, blocks) { ComposerPrediction() }
    var wasEmpty by remember(chat.active, chat.historyPosition, timing, model, preset.id, settings.replyBlocks) {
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
