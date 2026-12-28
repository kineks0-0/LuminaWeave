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
import io.github.kineks0_0.luminaweave.ui.components.plainLayoutState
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

// 只保留已由换行封闭的前缀。末段的行高、尾部留白仍会随追加内容变化。
internal class StreamBlocks(private val limit: Int, private val paragraphs: Boolean) {
    val complete = mutableListOf<String>()
    var tail = 0
        private set
    private var origin = 0
    private var previous = ""

    fun update(text: String, start: Int = 0): Int {
        if (origin != start || !text.regionMatches(start, previous, start, tail - start) ||
            paragraphs && previous.getOrNull(tail) == '\n' && text.getOrNull(tail) != '\n') {
            complete.clear()
            origin = start
            tail = start
        }
        val reused = complete.size
        while (paragraphs || text.length - tail > limit) {
            val end = blockEnd(text, tail, limit, paragraphs)
            if (end < 0) break
            complete.add(text.substring(tail, end))
            tail = end + 1
        }
        previous = text
        return reused
    }
}

internal class StreamLayout {
    private var format: LayoutInput? = null
    private lateinit var blocks: StreamBlocks
    private var results = emptyList<TextLayoutResult>()

    suspend fun measure(input: LayoutInput): List<TextLayoutResult> = withContext(Dispatchers.Default) {
        val next = input.copy(text = "")
        if (next != format) {
            format = next
            blocks = StreamBlocks(MessageBlockSize, input.paragraph > 0)
        }
        val reused = blocks.update(input.text)
        results = input.measurePlain(blocks.complete + input.text.substring(blocks.tail), results, reused)
        results
    }
}

private suspend fun LayoutInput.measurePlain(
    blocks: List<String>, previous: List<TextLayoutResult> = emptyList(), reused: Int = 0
) = withContext(Dispatchers.Default) {
    val measurer = TextMeasurer(resolver, locales, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    blocks.mapIndexed { index, block ->
        ensureActive()
        if (index < reused) return@mapIndexed previous[index]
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
                val layout = StreamLayout()
                snapshotFlow { current }.collect { this.value = layout.measure(it) }
            }
        } else plainLayoutState(cache, input) { input.measurePlain(messageBlocks(input.text, input.paragraph > 0)) }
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
