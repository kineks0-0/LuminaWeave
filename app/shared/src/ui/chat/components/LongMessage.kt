package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.LayoutInput
import io.github.kineks0_0.luminaweave.ui.components.MessageHeight
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.layoutInput
import io.github.kineks0_0.luminaweave.ui.components.messageHeight
import io.github.kineks0_0.luminaweave.ui.components.plainLayoutState
import kotlinx.collections.immutable.persistentListOf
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
    var complete = persistentListOf<String>()
        private set
    var tail = 0
        private set
    private var origin = 0
    private var previous = ""
    var trailingGap = false
        private set
    private var nextBreak: Int? = null

    fun update(text: String, start: Int = 0, visible: Int = text.length): Int {
        val changed = text !== previous
        if (origin != start || visible < tail ||
            changed && !text.regionMatches(start, previous, start, tail - start) ||
            trailingGap && (tail >= visible || text[tail] != '\n')) {
            complete = persistentListOf()
            origin = start
            tail = start
            nextBreak = null
        }
        if (changed) nextBreak = null
        val reused = complete.size
        while (paragraphs || visible - tail > limit) {
            // 同一批文本逐字显示时只查找一次断点。短段落的两个换行都出现后才能固定。
            val end = nextBreak ?: blockEnd(text, tail, limit, paragraphs).also { nextBreak = it }
            if (end < 0 || end >= visible || end - tail < limit && end + 1 >= visible) break
            complete = complete.adding(text.substring(tail, end))
            tail = end + 1
            nextBreak = null
        }
        previous = text
        trailingGap = paragraphs && tail > start && tail < visible && text[tail] == '\n'
        return reused
    }
}

// 分段边界和占位宽高随预排版结果一起缓存。滚动只需定位视口两端。
internal class PlainLayout(private val blocks: List<TextLayoutResult>, gap: Int) : List<TextLayoutResult> by blocks {
    private val ends = IntArray(size)
    val width = blocks.maxOf { it.size.width }
    val height get() = ends.last()

    init {
        var y = 0
        blocks.forEachIndexed { index, result ->
            val text = result.layoutInput.text
            if (gap > 0 && index > 0 && text.startsWith('\n') && text.isNotBlank()) y += gap
            y += result.size.height
            ends[index] = y
        }
    }

    fun top(index: Int) = ends[index] - blocks[index].size.height

    fun window(scroll: Int, viewport: Int): IntRange {
        if (size == 1 || height <= viewport) return indices
        fun after(y: Int) = ends.binarySearch(y).let { if (it < 0) it.inv() else it + 1 }
        val start = after(scroll - viewport)
        val end = (after(scroll + viewport * 2) + 1).coerceAtMost(size)
        return start until end
    }
}

internal class StreamLayout {
    private var format: LayoutInput? = null
    private lateinit var blocks: StreamBlocks
    private var results: PlainLayout? = null

    suspend fun measure(input: LayoutInput): PlainLayout = withContext(Dispatchers.Default) {
        val next = input.copy(text = "")
        if (next != format) {
            format = next
            blocks = StreamBlocks(MessageBlockSize, input.paragraph > 0)
        }
        val reused = blocks.update(input.text)
        input.measurePlain(blocks.complete + input.text.substring(blocks.tail), results.orEmpty(), reused).also { results = it }
    }
}

private suspend fun LayoutInput.measurePlain(
    blocks: List<String>, previous: List<TextLayoutResult> = emptyList(), reused: Int = 0
) = withContext(Dispatchers.Default) {
    val measurer = TextMeasurer(resolver, locales, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    val results = blocks.mapIndexed { index, block ->
        ensureActive()
        if (index < reused) return@mapIndexed previous[index]
        val effective = if (paragraph > 0) style.blockStyle(index == 0, index == blocks.lastIndex) else style
        measurer.measure(AnnotatedString(block), effective, constraints = bounds)
    }
    PlainLayout(results, with(density) { paragraph.dp.roundToPx() })
}

@Composable
internal fun LongMessage(
    cache: RenderCache, value: String, modifier: Modifier, style: TextStyle, height: MessageHeight? = null,
    onReady: (() -> Unit)? = null, streaming: Boolean = false
) {
    val merged = LocalTextStyle.current.merge(style)
    val color = merged.color.takeOrElse { LocalContentColor.current }
    BoxWithConstraints(modifier) {
        val input = layoutInput(value, constraints.maxWidth, merged)
        val measured by if (streaming) {
            val current by rememberUpdatedState(input)
            produceState<PlainLayout?>(null) {
                val layout = StreamLayout()
                snapshotFlow { current }.collect { this.value = layout.measure(it) }
            }
        } else plainLayoutState(cache, input) { input.measurePlain(messageBlocks(input.text, input.paragraph > 0)) }
        var previous by remember(if (streaming) null else value) { mutableStateOf<PlainLayout?>(null) }
        val layouts = measured ?: previous
        if (layouts == null) {
            Spacer(Modifier.messageHeight(height, ready = false).height(24.dp))
            return@BoxWithConstraints
        }
        SideEffect { previous = layouts }
        val viewport = LocalWindowInfo.current.containerSize.height.coerceAtLeast(1)
        var scroll by remember { mutableIntStateOf(0) }
        val shown = remember(layouts, viewport) {
            derivedStateOf(structuralEqualityPolicy()) { layouts.window(scroll, viewport) }
        }.value
        var positioned by remember { mutableStateOf(false) }
        if (measured != null && onReady != null && positioned) SideEffect(onReady)
        Layout(
            modifier = Modifier.messageHeight(height, ready = measured != null).onGloballyPositioned {
                scroll = -it.positionInRoot().y.toInt()
                positioned = true
            },
            content = {
                for (index in shown) key(index) {
                    val result = layouts[index]
                    Canvas(Modifier.semantics {
                        text = result.layoutInput.text
                        getTextLayoutResult { it.add(result) }
                    }) { drawText(result, color) }
                }
            }
        ) { children, bounds ->
            val placed = children.mapIndexed { i, child ->
                val size = layouts[shown.first + i].size
                child.measure(Constraints.fixed(size.width, size.height))
            }
            layout(bounds.constrainWidth(layouts.width), bounds.constrainHeight(layouts.height)) {
                placed.forEachIndexed { i, child -> child.placeRelative(0, layouts.top(shown.first + i)) }
            }
        }
    }
}
