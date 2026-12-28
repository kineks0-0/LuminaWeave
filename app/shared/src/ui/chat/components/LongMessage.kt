package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.LayoutInput
import io.github.kineks0_0.luminaweave.ui.components.MessageHeight
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.layoutInput
import io.github.kineks0_0.luminaweave.ui.components.messageHeight
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MessageBlockSize = 1536

// 只在换行处分段，保留原有换行和段内排版。
internal fun messageBlocks(value: String, paragraphs: Boolean = false) = buildList {
    var start = 0
    while (true) {
        val end = blockEnd(value, start, MessageBlockSize, paragraphs)
        if (end < 0) break
        add(value.substring(start, end))
        start = end + 1
    }
    add(value.substring(start))
}

private suspend fun LayoutInput.measurePlain() = withContext(Dispatchers.Default) {
    val measurer = TextMeasurer(resolver, locales, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    val blocks = messageBlocks(text, paragraph > 0)
    blocks.mapIndexed { index, block ->
        ensureActive()
        val effective = if (paragraph > 0) style.blockStyle(index == 0, index == blocks.lastIndex) else style
        measurer.measure(AnnotatedString(block), effective, constraints = bounds)
    }
}

@Composable
internal fun LongMessage(
    cache: RenderCache, value: String, modifier: Modifier, style: TextStyle, height: MessageHeight? = null,
    onReady: (() -> Unit)? = null, streaming: Boolean = false
) {
    val merged = LocalTextStyle.current.merge(style)
    val color = merged.color.takeOrElse { LocalContentColor.current }
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val input = layoutInput(value, constraints.maxWidth, merged)
        val measured by if (streaming) {
            val current by rememberUpdatedState(input)
            produceState<List<TextLayoutResult>?>(null) {
                snapshotFlow { current }.collect { this.value = it.measurePlain() }
            }
        } else {
            val state = remember(cache, input) { mutableStateOf(cache.plainSizes[input]) }
            if (state.value == null) LaunchedEffect(cache, input) {
                state.value = cache.plainSizes.load(input) {
                    val start = TimeSource.Monotonic.markNow()
                    val result = input.measurePlain()
                    val nanos = start.elapsedNow().inWholeNanoseconds
                    if (MessageStats.enabled) MessageStats.blockNanos = nanos
                    cache.plainSizes.store(input, result, nanos)
                    result
                }
            }
            state
        }
        var previous by remember(if (streaming) null else value) { mutableStateOf<List<TextLayoutResult>?>(null) }
        val layouts = measured ?: previous
        if (layouts == null) {
            Spacer(Modifier.messageHeight(height, ready = false).height(24.dp))
            return@BoxWithConstraints
        }
        SideEffect { previous = layouts }
        if (measured != null && onReady != null) SideEffect(onReady)
        Column(Modifier.messageHeight(height, ready = measured != null)) {
            layouts.forEachIndexed { index, result ->
                val block = result.layoutInput.text
                if (input.paragraph > 0 && index > 0 && block.startsWith('\n') && block.isNotBlank()) {
                    Spacer(Modifier.height(input.paragraph.dp))
                }
                val size = result.size
                var visible by remember { mutableStateOf(false) }
                Canvas(Modifier.size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })
                    .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
                    .semantics {
                        text = block
                        getTextLayoutResult { it.add(result) }
                    }) {
                    if (visible) drawText(result, color)
                }
            }
        }
    }
}
