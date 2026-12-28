package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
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
import io.github.kineks0_0.luminaweave.domain.chat.matchesFence
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageBlockSize
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import io.github.kineks0_0.luminaweave.ui.theme.FeedbackMillis
import io.github.kineks0_0.luminaweave.ui.theme.Quiet
import io.github.kineks0_0.luminaweave.ui.theme.Radius
import io.github.kineks0_0.luminaweave.ui.theme.TouchTarget
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.MarkdownElementTypes as Elements
import org.intellij.markdown.MarkdownTokenTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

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

private fun MarkdownTypography.styleFor(node: ASTNode): TextStyle? = when (node.type) {
    Elements.PARAGRAPH -> paragraph
    Elements.ATX_1, Elements.SETEXT_1 -> h1
    Elements.ATX_2, Elements.SETEXT_2 -> h2
    Elements.ATX_3 -> h3
    Elements.ATX_4 -> h4
    Elements.ATX_5 -> h5
    Elements.ATX_6 -> h6
    else -> null
}

private fun ASTNode.textNode() = if (type == Elements.PARAGRAPH) this else children.firstOrNull {
    it.type == MarkdownTokenTypes.ATX_CONTENT || it.type == MarkdownTokenTypes.SETEXT_CONTENT
} ?: this

private class Block(val nodes: List<ASTNode>, val complex: Boolean = false)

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
            if (start < index) add(Block(nodes.subList(start, index)))
            add(Block(listOf(node), complex = true))
            start = index + 1
        } else if (node.endOffset - nodes[start].startOffset >= MessageBlockSize / 2 || index - start >= 31) {
            add(Block(nodes.subList(start, index + 1)))
            start = index + 1
        }
    }
    if (start < nodes.size) add(Block(nodes.subList(start, nodes.size)))
}

private suspend fun LayoutInput.measureParagraphs(
    blocks: List<Block>, typography: MarkdownTypography, settings: AnnotatorSettings, spacing: Int,
    cards: Map<Int, CardSize>, behindPreview: Boolean
): Array<IntSize?> = withContext(Dispatchers.Default) {
    val measurer = TextMeasurer(resolver, locales, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    val sizes = arrayOfNulls<IntSize>(blocks.size)
    // 普通阅读首尾立即显示。预览交接时还不知道可见位置，首尾文字也需要占位尺寸。
    val range = if (behindPreview) blocks.indices else 1 until blocks.lastIndex
    for (index in range) {
        ensureActive()
        val nodes = blocks[index].nodes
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
            val annotated = text.buildMarkdownAnnotatedString(node.textNode(), nodeStyle, settings)
            val size = measurer.measure(annotated, nodeStyle, constraints = bounds).size
            height += size.height
            if (node.extraParagraph()) height += with(density) { paragraph.dp.roundToPx() }
            widest = maxOf(widest, size.width)
        }
        sizes[index] = IntSize(widest, height)
    }
    sizes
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
        content.buildMarkdownAnnotatedString(node.textNode(), style, settings)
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
private fun CardBlock(height: MessageHeight, offset: Int, spacing: Int, modifier: Modifier, content: @Composable () -> Unit) {
    @Composable fun card() {
        Column(modifier.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            val size = height.card(constraints.maxWidth, offset, CardSize(child.width, child.height), spacing)
            layout(constraints.constrainWidth(size.width), constraints.constrainHeight(size.height)) { child.place(0, 0) }
        }) { content() }
    }
    // 首次实测和已经显示的控件保持挂载，只有尺寸匹配的历史卡片才用占位。
    val queue = LocalMessageBlocks.current?.cards
    val defer = remember(height.cardLayout, offset) { height.available }
    if (!defer || queue == null) return card()
    val state = remember { SubcomposeLayoutState() }
    var pending by remember { mutableStateOf(true) }
    var fading by remember { mutableStateOf(false) }
    val color = Quiet
    fun Modifier.placeholder(opacity: () -> Float = { 1f }) = drawBehind {
        drawRoundRect(color, cornerRadius = CornerRadius(Radius.Sm.toPx()), alpha = opacity())
    }
    val body: @Composable () -> Unit = {
        SideEffect { pending = false }
        card()
    }
    SubcomposeLayout(state) { constraints ->
        val cached = if (pending) height.get(constraints.maxWidth)?.cards?.get(offset) else null
        val slot = if (cached == null) subcompose(Unit, body) else subcompose("placeholder") {
            var visible by remember { mutableStateOf(false) }
            LaunchedEffect(queue, constraints) {
                queue.awaitTurn { visible }
                val composition = state.createPausedPrecomposition(Unit, body)
                try {
                    // 给 120 Hz 下的列表布局和绘制留出时间，复杂卡片可跨多帧组合。
                    while (!composition.isComplete) {
                        val start = TimeSource.Monotonic.markNow()
                        if (composition.resume { start.elapsedNow().inWholeMilliseconds >= 5 }) break
                        queue.awaitTurn { visible }
                    }
                    composition.apply().premeasure(0, constraints)
                    fading = true
                } finally {
                    if (!composition.isComplete) composition.cancel()
                }
            }
            val size = with(LocalDensity.current) { Modifier.size(cached.width.toDp(), cached.height.toDp()) }
            Spacer(size.placeholder().onGloballyPositioned {
                visible = !it.boundsInWindow().isEmpty
            })
        }
        val child = slot.single().measure(constraints)
        // 只淡出占位层，卡片本身不参与逐帧重组和测量。
        val cover = if (!fading) null else subcompose("fade") {
            val opacity = remember { Animatable(1f) }
            val spec = motionTween<Float>(FeedbackMillis)
            LaunchedEffect(Unit) {
                opacity.animateTo(0f, spec)
                fading = false
            }
            Spacer(Modifier.placeholder { opacity.value })
        }.single().measure(Constraints.fixed(child.width, child.height))
        layout(child.width, child.height) {
            child.place(0, 0)
            cover?.placeWithLayer(0, 0)
        }
    }
}

@Composable
internal fun MarkdownBlocks(
    state: State.Success, components: MarkdownComponents, modifier: Modifier, style: TextStyle, cache: RenderCache?,
    height: MessageHeight?, onReady: (() -> Unit)?, firstLineAction: (@Composable () -> Unit)?, behindPreview: Boolean
) {
    val first = if (firstLineAction == null) null else state.node.children.firstOrNull { it.type != MarkdownTokenTypes.EOL }
    val spacing = with(LocalDensity.current) { LocalMarkdownPadding.current.block.roundToPx() }
    val short = state.content.length <= MessageBlockSize
    @Composable
    fun render(node: ASTNode) {
        if (height?.cardLanguage != null && node.matchesFence(state.content, height.cardLanguage)) {
            val block = if (short) Modifier.blockTransition(height.transitions) else Modifier
            CardBlock(height, node.startOffset, spacing, block) { MarkdownElement(node, components, state.content) }
        } else if (node === first && firstLineAction != null) FirstLineWithAction(node, components, state.content, firstLineAction)
        else MarkdownElement(node, components, state.content)
    }
    if (short) {
        Column(modifier.messageHeight(height, ready = true)) { state.node.children.forEach { render(it) } }
        if (onReady != null) SideEffect(onReady)
        return
    }
    val typography = LocalMarkdownTypography.current
    val blocks = remember(state) { state.blocks(typography) }
    val staged = remember(state.content) { behindPreview }
    BoxWithConstraints(modifier) {
        val input = layoutInput(state.content, constraints.maxWidth, style, LocalMarkdownImages.current, height?.cardLayout)
        var measured by remember(cache, input) { mutableStateOf(cache?.markdownSizes?.get(input)) }
        // 同一篇正文改变窗口宽度或字号时，继续使用上一次的尺寸，避免滚动范围归零。
        var previous by remember(state.content) { mutableStateOf<Array<IntSize?>?>(null) }
        if (measured == null) {
            val settings = annotatorSettings()
            val cards = height?.get(input.width)?.cards.orEmpty()
            LaunchedEffect(cache, input) {
                suspend fun measure(): Array<IntSize?> {
                    val start = TimeSource.Monotonic.markNow()
                    val result = input.measureParagraphs(blocks, typography, settings, spacing, cards, staged)
                    cache?.markdownSizes?.store(input, result, start.elapsedNow().inWholeNanoseconds)
                    return result
                }
                measured = cache?.markdownSizes?.load(input) { measure() } ?: measure()
            }
        }
        val sizes = measured ?: previous
        if (sizes == null) {
            Spacer(Modifier.messageHeight(height, ready = false).height(24.dp))
            return@BoxWithConstraints
        }
        SideEffect { previous = sizes }
        // 预览仍覆盖正文时，先按块高定位，再实测可见段落。
        var positioned by remember(state.content) { mutableStateOf(false) }
        val viewport = LocalWindowInfo.current.containerSize.height
        val edges = if (staged) null else remember(sizes, viewport) {
            var top = 0
            var bottom = 0
            BooleanArray(sizes.size).apply {
                for (i in sizes.indices) {
                    val last = sizes.lastIndex - i
                    if (top < viewport) this[i] = true
                    if (bottom < viewport) this[last] = true
                    top += sizes[i]?.height ?: 0
                    bottom += sizes[last]?.height ?: 0
                }
            }
        }
        val placement = when {
            onReady == null -> Modifier
            !positioned -> Modifier.onGloballyPositioned { positioned = true }
            else -> Modifier.onGloballyPositioned { onReady() }
        }
        val queue = remember(state.content) { Mutex() }
        Column(placement.messageHeight(height, ready = measured != null)) {
            for ((index, block) in blocks.withIndex()) {
                val size = sizes[index]
                var nearby by remember(state.content) { mutableStateOf(size == null || edges?.get(index) == true) }
                var preload by remember(state.content) { mutableStateOf(false) }
                val position = Modifier.onGloballyPositioned {
                    val top = it.positionInRoot().y
                    val height = it.findRootCoordinates().size.height
                    val distance = maxOf(top - height, -top - it.size.height)
                    val margin = if (block.complex) height else 2 * height
                    nearby = distance < 0 || nearby && distance < margin
                    preload = !nearby && distance < height
                }
                // 可见块不排队。屏外一屏内的块每帧最多补一个，滚远时取消。
                if (!behindPreview && preload && !nearby) LaunchedEffect(queue) {
                    queue.withLock { withFrameNanos { if (preload) nearby = true } }
                }
                if (nearby || size == null) {
                    val body = if (height != null && block.complex) position.blockTransition(height.transitions) else position
                    Column(body.onSizeChanged { measured?.set(index, it) }) {
                        block.nodes.forEach { render(it) }
                    }
                } else {
                    Spacer(position.size(with(input.density) { size.width.toDp() }, with(input.density) { size.height.toDp() }))
                }
            }
        }
    }
}
