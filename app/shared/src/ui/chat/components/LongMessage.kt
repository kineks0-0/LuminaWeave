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
import kotlin.time.TimeSource

internal const val MessageBlockSize = 1536

// 只在换行处分段，保留原有换行和段内排版。
internal fun messageBlocks(value: String) = buildList {
    var start = 0
    while (true) {
        val end = value.indexOf('\n', start + MessageBlockSize)
        if (end < 0) break
        add(value.substring(start, end))
        start = end + 1
    }
    add(value.substring(start))
}

// 各段只保留尺寸。字体、密度或布局方向变化时 rememberTextMeasurer 会更换实例。
internal class MessageLayout(
    val value: String, val width: Int, val style: TextStyle, val measurer: TextMeasurer
) {
    private val bounds = Constraints(maxWidth = width)
    val blocks = messageBlocks(value).map { AnnotatedString(it) }
    val sizes = blocks.map { measure(it).size }

    fun measure(block: AnnotatedString): TextLayoutResult {
        val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
        return measurer.measure(block, style, constraints = bounds).also {
            if (start != null) MessageStats.blockNanos = start.elapsedNow().inWholeNanoseconds
        }
    }
}

@Composable
internal fun LongMessage(
    entry: MessageDisplay.Entry, value: String, modifier: Modifier, measurer: TextMeasurer, style: TextStyle
) {
    val merged = LocalTextStyle.current.merge(style)
    val color = merged.color.takeOrElse { LocalContentColor.current }
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val layout = remember(entry, value, width, merged, measurer) {
            val old = entry.layout
            if (old != null && old.value == value && old.width == width && old.style == merged && old.measurer === measurer) {
                if (MessageStats.enabled) MessageStats.sizeHits++
                old
            } else MessageLayout(value, width, merged, measurer).also { entry.layout = it }
        }
        Column {
            layout.blocks.forEachIndexed { index, block ->
                val size = layout.sizes[index]
                val result = remember(layout, index) { lazy(LazyThreadSafetyMode.NONE) { layout.measure(block) } }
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
