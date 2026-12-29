package io.github.kineks0_0.luminaweave.ui.render

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import com.mikepenz.markdown.annotator.AnnotatorSettings
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownText
import com.mikepenz.markdown.model.State
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.theme.FeedbackMillis
import io.github.kineks0_0.luminaweave.ui.theme.Quiet
import io.github.kineks0_0.luminaweave.ui.theme.Radius
import io.github.kineks0_0.luminaweave.ui.theme.TouchTarget
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.MarkdownElementTypes as Elements
import org.intellij.markdown.MarkdownTokenTypes
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val NodesPerBlock = 32

// 表格和引用可以在很短的正文中占满多屏，按现有分块上限决定是否只排版可见区域。
internal val State.needsViewport: Boolean
    get() = this is State.Success && (content.length > MessageBlockSize || node.children.size > NodesPerBlock)

internal data class LayoutInput(
    val text: String, val width: Int, val style: TextStyle, val density: Density,
    val direction: LayoutDirection, val resolver: FontFamily.Resolver, val locales: LocaleList,
    val images: Boolean, val paragraph: Int = 0,
    val cardLayout: String? = null
)

@Composable
internal fun layoutInput(text: String, width: Int, style: TextStyle, images: Boolean = false, cardLayout: String? = null) =
    LayoutInput(text, width, style, LocalDensity.current, LocalLayoutDirection.current, LocalFontFamilyResolver.current,
        LocalLocaleList.current, images, LocalParagraphGap.current, cardLayout)

internal fun MarkdownTypography.styleFor(node: ASTNode): TextStyle? = when (node.type) {
    Elements.PARAGRAPH -> paragraph
    Elements.ATX_1, Elements.SETEXT_1 -> h1
    Elements.ATX_2, Elements.SETEXT_2 -> h2
    Elements.ATX_3 -> h3
    Elements.ATX_4 -> h4
    Elements.ATX_5 -> h5
    Elements.ATX_6 -> h6
    else -> null
}

internal fun ASTNode.textNode() = if (type == Elements.PARAGRAPH) this else children.firstOrNull {
    it.type == MarkdownTokenTypes.ATX_CONTENT || it.type == MarkdownTokenTypes.SETEXT_CONTENT
} ?: this

internal class Block(val start: Int, val end: Int, val complex: Boolean = false)
internal data class MarkdownLayout(
    val blocks: List<Block>, val sizes: PersistentList<IntSize?>, val estimates: Set<Int>
)

// 只在顶层节点之间分块。表格、引用和图片单独实测，不影响相邻段落的后台测量。
private fun State.Success.blocks(typography: MarkdownTypography) = buildList {
    val nodes = node.children
    var start = 0
    var image = content.indexOf("![")
    for ((index, node) in nodes.withIndex()) {
        if (image in 0 until node.startOffset) image = content.indexOf("![", node.startOffset)
        val complex = node.type != MarkdownTokenTypes.EOL &&
            (typography.styleFor(node) == null || image in node.startOffset until node.endOffset)
        if (complex) {
            if (start < index) add(Block(start, index))
            add(Block(index, index + 1, complex = true))
            start = index + 1
        } else if (node.endOffset - nodes[start].startOffset >= MessageBlockSize / 2 || index - start + 1 >= NodesPerBlock) {
            add(Block(start, index + 1))
            start = index + 1
        }
    }
    if (start < nodes.size) add(Block(start, nodes.size))
}

private suspend fun LayoutInput.measureParagraphs(
    state: State.Success, typography: MarkdownTypography, settings: AnnotatorSettings, spacing: Int,
    cards: Map<Int, CardSize>, behindPreview: Boolean
): MarkdownLayout = withContext(Dispatchers.Default) {
    val blocks = state.blocks(typography)
    val measurer = TextMeasurer(resolver, locales, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    val sizes = arrayOfNulls<IntSize>(blocks.size)
    val estimates = mutableSetOf<Int>()
    // 普通阅读首尾立即显示。预览交接时还不知道可见位置，首尾文字也需要占位尺寸。
    val range = if (behindPreview) blocks.indices else 1 until blocks.lastIndex
    for (index in range) {
        ensureActive()
        val nodes = state.node.children.subList(blocks[index].start, blocks[index].end)
        if (blocks[index].complex) {
            // 首尾的图片、表格和卡片仍直接实测，避免用源码高度交接。
            if (index == 0 || index == blocks.lastIndex) continue
            val node = nodes.single()
            val cached = cards[node.startOffset]
            if (cached != null) {
                sizes[index] = IntSize(cached.width, cached.height)
                continue
            }
            // 没有实测尺寸的屏外复杂块先按原文预留空间。
            estimates.add(index)
            val source = AnnotatedString(text.substring(node.startOffset, node.endOffset))
            val size = measurer.measure(source, style, constraints = bounds).size
            sizes[index] = IntSize(size.width, size.height + spacing)
            continue
        }
        var height = nodes.size * spacing
        var widest = 0
        for (node in nodes) {
            if (node.type == MarkdownTokenTypes.EOL) continue
            val nodeStyle = typography.styleFor(node) ?: continue
            val annotated = if (node.type == Elements.PARAGRAPH) text.paragraphText(node, settings)
                else text.buildMarkdownAnnotatedString(node.textNode(), nodeStyle, settings)
            val size = measurer.measure(annotated, nodeStyle, constraints = bounds).size
            height += size.height
            if (node.extraParagraph()) height += with(density) { paragraph.dp.roundToPx() }
            widest = maxOf(widest, size.width)
        }
        sizes[index] = IntSize(widest, height)
    }
    MarkdownLayout(blocks, sizes.asList().toPersistentList(), estimates)
}

@Composable
private fun FirstLineWithAction(
    node: ASTNode, components: MarkdownComponents, content: String, action: @Composable () -> Unit
) {
    val style = LocalMarkdownTypography.current.styleFor(node)
    if (style == null || content.indexOf("![", node.startOffset) in node.startOffset until node.endOffset) {
        // 图片、表格和代码块保留完整宽度。
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { action() }
        MarkdownElement(node, components, content)
        return
    }
    val settings = annotatorSettings()
    val text = remember(content, node, style, settings) {
        if (node.type == Elements.PARAGRAPH) content.paragraphText(node, settings)
        else content.buildMarkdownAnnotatedString(node.textNode(), style, settings)
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = (constraints.maxWidth - with(density) { TouchTarget.roundToPx() }).coerceAtLeast(1)
        val layout = measurer.measure(text, style, maxLines = 2, constraints = Constraints(maxWidth = width))
        val end = layout.getLineEnd(0)
        // 软换行只影响首行排版，保留原文字、链接和行内样式的下标。
        val wrapped = remember(text, end) {
            if (end in 1 until text.length && text[end - 1] != '\n') {
                AnnotatedString.Builder(text).apply { addStyle(ParagraphStyle(), 0, end) }.toAnnotatedString()
            } else text
        }
        val top = ((TouchTarget - with(density) { layout.getLineBottom(0).toDp() }) / 2).coerceAtLeast(0.dp)
        val label = if (node.type == Elements.PARAGRAPH) Modifier else Modifier.semantics { heading() }
        MarkdownText(wrapped, node, label.padding(top = top), style, sourceContent = content)
        Box(Modifier.align(Alignment.TopEnd)) { action() }
    }
}

@Composable
private fun CardBlock(height: MessageHeight, offset: Int, spacing: Int, content: @Composable () -> Unit) {
    @Composable fun card() {
        Column(Modifier.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            val size = height.card(constraints.maxWidth, offset, CardSize(child.width, child.height), spacing)
            layout(constraints.constrainWidth(size.width), constraints.constrainHeight(size.height)) { child.place(0, 0) }
        }) { content() }
    }
    val blocks = LocalMessageBlocks.current ?: return card()
    val color = Quiet
    fun Modifier.placeholder(opacity: () -> Float = { 1f }) = drawBehind {
        drawRoundRect(color, cornerRadius = CornerRadius(Radius.Sm.toPx()), alpha = opacity())
    }
    BoxWithConstraints {
        var mounted by remember { mutableStateOf(false) }
        var placeholderVisible by remember { mutableStateOf(false) }
        val cached = if (mounted) null else height.cardSize(constraints.maxWidth, offset)
        if (!mounted && (cached == null || !placeholderVisible || blocks.flinging.value)) {
            val size = if (cached != null) with(LocalDensity.current) {
                Modifier.size(cached.width.toDp(), cached.height.toDp())
            } else {
                height.pendingSize()
                // 同屏历史卡片一起恢复，只有缺少实测尺寸的卡片逐帧挂载。
                if (placeholderVisible && !blocks.flinging.value) LaunchedEffect(blocks.firstMount) {
                    blocks.firstMount.withLock { withFrameNanos { mounted = true } }
                }
                Modifier.fillMaxWidth().height(TouchTarget * 2)
            }
            Spacer(size.placeholder().onGloballyPositioned {
                placeholderVisible = !it.boundsInWindow().isEmpty
            })
            return@BoxWithConstraints
        }
        if (!mounted) SideEffect { mounted = true }
        card()
        if (placeholderVisible) {
            val opacity = remember { Animatable(1f) }
            val spec = motionTween<Float>(FeedbackMillis)
            LaunchedEffect(Unit) {
                opacity.animateTo(0f, spec)
                placeholderVisible = false
            }
            Spacer(Modifier.matchParentSize().placeholder { opacity.value })
        }
    }
}

// 分块的实测高度包含当前动画进度，持久化尺寸仍由内部布局记录最终值。
private class MarkdownViewport(val layout: MarkdownLayout, viewport: Int, previous: List<Int>?) {
    val firstLayout = previous == null
    val sizes = layout.sizes.builder()
    val estimates = layout.estimates.toMutableSet()
    val ends = IntArray(sizes.size)
    var shown by mutableStateOf(buildList {
        if (previous != null) addAll(previous.filter { it in sizes.indices })
        var top = 0
        var bottom = 0
        for (index in sizes.indices) {
            val last = sizes.lastIndex - index
            if (sizes[index] == null || top < viewport) add(index)
            if (bottom < viewport) add(last)
            top += sizes[index]?.height ?: 0
            bottom += sizes[last]?.height ?: 0
        }
    }.distinct().sorted())
        private set
    var preload by mutableStateOf(IntRange.EMPTY)
        private set
    private var visible: IntRange? = null
    private var retained = IntRange.EMPTY

    private fun range(top: Int, bottom: Int): IntRange {
        if (bottom <= 0 || ends.isEmpty() || top >= ends.last()) return IntRange.EMPTY
        fun after(y: Int) = ends.binarySearch(y).let { if (it < 0) it.inv() else it + 1 }
        return after(top)..after(bottom - 1).coerceAtMost(ends.lastIndex)
    }

    // 滚动只定位区间边界。复杂块离屏一屏后释放，普通段落多保留一屏。
    fun position(scroll: Int, height: Int): Boolean {
        val current = range(scroll, scroll + height)
        val near = range(scroll - height, scroll + 2 * height)
        val keep = range(scroll - 2 * height, scroll + 3 * height)
        if (current == visible && near == preload && keep == retained) return true
        visible = current
        preload = near
        retained = keep
        val ready = current.all { it in shown }
        val previous = shown.filter { sizes[it] == null || it in near || !layout.blocks[it].complex && it in keep }
        shown = (previous + current).distinct().sorted()
        return ready
    }

    fun restore(index: Int) {
        if (index in preload && index !in shown) shown = (shown + index).sorted()
    }
}

@Composable
internal fun MarkdownBlocks(
    state: State.Success, components: MarkdownComponents, modifier: Modifier, style: TextStyle, cache: RenderCache?,
    height: MessageHeight?, onReady: (() -> Unit)?, firstLineAction: (@Composable () -> Unit)?, behindPreview: Boolean,
    paceLayout: Boolean
) {
    val first = if (firstLineAction == null) null else state.node.children.firstOrNull { it.type != MarkdownTokenTypes.EOL }
    val spacing = with(LocalDensity.current) { LocalMarkdownPadding.current.block.roundToPx() }
    @Composable
    fun render(node: ASTNode) {
        if (height?.cardLanguage != null && LocalMessageFences.current[node.startOffset]?.language == height.cardLanguage) {
            CardBlock(height, node.startOffset, spacing) { MarkdownElement(node, components, state.content) }
        } else if (node === first && firstLineAction != null) FirstLineWithAction(node, components, state.content, firstLineAction)
        else MarkdownElement(node, components, state.content)
    }
    if (!state.needsViewport) {
        Column(modifier.messageHeight(height, ready = true)) { state.node.children.forEach { render(it) } }
        if (onReady != null) SideEffect(onReady)
        return
    }
    val typography = LocalMarkdownTypography.current
    val staged = remember(state.content) { behindPreview }
    BoxWithConstraints(modifier) {
        val input = layoutInput(state.content, constraints.maxWidth, style, LocalMarkdownImages.current, height?.cardLayout)
        val settings = annotatorSettings()
        val cards = height?.get(input.width)?.cards.orEmpty()
        val measured by renderState(cache, input, { cache?.markdownSizes?.prepared(input) }) {
            suspend fun measure() = input.measureParagraphs(state, typography, settings, spacing, cards, staged)
            cache?.markdownSizes?.compute(input) { measure() } ?: measure()
        }
        // 每个视图独立修正尺寸。宽度或字号变化时沿用上一版，避免滚动范围归零。
        var previous by remember(state.content) { mutableStateOf<MarkdownViewport?>(null) }
        val layout = measured ?: previous?.layout
        if (layout == null) {
            Spacer(Modifier.messageHeight(height, ready = false).height(24.dp))
            return@BoxWithConstraints
        }
        val viewport = LocalWindowInfo.current.containerSize.height
        val window = remember(layout) {
            val edge = if (staged || previous != null) 0 else viewport
            MarkdownViewport(layout, edge, previous?.shown)
        }
        SideEffect { previous = window }
        val sizes = window.sizes
        val estimates = window.estimates
        // 预览交接后，每帧最多预装一块，区间改变时取消旧任务。
        if (!behindPreview) LaunchedEffect(window, window.preload) {
            for (index in window.preload) if (index !in window.shown) {
                withFrameNanos { window.restore(index) }
            }
        }
        val target = window.shown
        val shown = if (paceLayout && window.firstLayout && measured != null) {
            var count by remember(window) { mutableIntStateOf(1) }
            if (count >= target.size) target else {
                LaunchedEffect(window, target.size) {
                    while (count < target.size) withFrameNanos { count++ }
                }
                // 从末尾开始预排，缺少占位尺寸的块必须立即实测。
                target.filterIndexed { i, index -> i >= target.size - count || layout.sizes[index] == null }
            }
        } else target
        var positioned by remember(window) { mutableStateOf(false) }
        val ready = if (positioned && measured != null && shown.size == target.size) onReady else null
        val placement = Modifier.onGloballyPositioned {
            val complete = window.position(-it.positionInRoot().y.toInt(), it.findRootCoordinates().size.height)
            if (onReady != null) positioned = true
            if (complete) ready?.invoke()
        }
        Layout(modifier = placement.messageHeight(height, ready = measured != null, estimates = estimates), content = {
            for (index in shown) key(index) {
                val block = layout.blocks[index]
                Column(Modifier.layout { measurable, constraints ->
                    val child = measurable.measure(constraints)
                    val actual = IntSize(child.width, child.height)
                    val canRecord = measured != null && (!block.complex || height?.provisional != true)
                    if (canRecord && (estimates.remove(index) || sizes[index] != actual)) {
                        sizes[index] = actual
                        cache?.markdownSizes?.update(input) {
                            it.copy(sizes = it.sizes.replacingAt(index, actual),
                                estimates = if (index in it.estimates) it.estimates - index else it.estimates)
                        }
                    }
                    layout(child.width, child.height) { child.place(0, 0) }
                }) {
                    for (i in block.start until block.end) render(state.node.children[i])
                }
            }
        }) { children, bounds ->
            val childBounds = bounds.copy(minWidth = 0, minHeight = 0)
            val placed = children.map { it.measure(childBounds) }
            var width = 0
            var pixels = 0
            var next = 0
            for (index in sizes.indices) {
                val child = if (shown.getOrNull(next) == index) placed[next++] else null
                width = maxOf(width, child?.width ?: sizes[index]!!.width)
                pixels += child?.height ?: sizes[index]!!.height
                window.ends[index] = pixels
            }
            layout(bounds.constrainWidth(width), bounds.constrainHeight(pixels)) {
                placed.forEachIndexed { i, child -> child.placeRelative(0, window.ends[shown[i]] - child.height) }
            }
        }
    }
}
