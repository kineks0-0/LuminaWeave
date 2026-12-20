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
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.layoutInput
import kotlin.time.TimeSource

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

private class MessageLayout(value: String, width: Int, val style: TextStyle, val measurer: TextMeasurer, val paragraphs: Boolean) {
    private val bounds = Constraints(maxWidth = width)
    val blocks = messageBlocks(value, paragraphs).map { AnnotatedString(it) }

    fun measure(index: Int): TextLayoutResult {
        val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
        val effective = if (paragraphs) style.blockStyle(index == 0, index == blocks.lastIndex) else style
        return measurer.measure(blocks[index], effective, constraints = bounds).also {
            if (start != null) MessageStats.blockNanos = start.elapsedNow().inWholeNanoseconds
        }
    }
}

@Composable
internal fun LongMessage(
    cache: RenderCache, value: String, modifier: Modifier, measurer: TextMeasurer, style: TextStyle
) {
    val merged = LocalTextStyle.current.merge(style)
    val color = merged.color.takeOrElse { LocalContentColor.current }
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val input = layoutInput(value, width, merged)
        val layout = remember(input, measurer) { MessageLayout(value, width, merged, measurer, input.paragraph > 0) }
        val sizes = remember(cache, input) {
            cache.plainSizes.getOrCompute(input) { layout.blocks.indices.map { layout.measure(it).size } }
        }
        Column {
            layout.blocks.forEachIndexed { index, block ->
                if (input.paragraph > 0 && index > 0 && block.startsWith('\n') && block.isNotBlank()) {
                    Spacer(Modifier.height(input.paragraph.dp))
                }
                val size = sizes[index]
                val result = remember(layout, index) { lazy(LazyThreadSafetyMode.NONE) { layout.measure(index) } }
                var visible by remember { mutableStateOf(false) }
                Canvas(Modifier.size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })
                    .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
                    .semantics {
                        text = block
                        getTextLayoutResult { it.add(result.value) }
                    }) {
                    if (visible) drawText(result.value, color)
                }
            }
        }
    }
}
