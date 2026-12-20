package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import com.mikepenz.markdown.annotator.AnnotatorSettings
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.model.State
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageBlockSize
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.MarkdownElementTypes as Elements
import org.intellij.markdown.MarkdownTokenTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

internal data class LayoutInput(
    val text: String, val width: Int, val style: TextStyle, val density: Density,
    val direction: LayoutDirection, val resolver: FontFamily.Resolver, val images: Boolean, val paragraph: Int = 0
)

@Composable
internal fun layoutInput(text: String, width: Int, style: TextStyle, images: Boolean = false) =
    LayoutInput(text, width, style, LocalDensity.current, LocalLayoutDirection.current, LocalFontFamilyResolver.current, images, LocalParagraphGap.current)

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
        } else if (node.endOffset - nodes[start].startOffset >= MessageBlockSize || index - start >= 63) {
            add(Block(nodes.subList(start, index + 1)))
            start = index + 1
        }
    }
    if (start < nodes.size) add(Block(nodes.subList(start, nodes.size)))
}

private suspend fun LayoutInput.measureParagraphs(
    blocks: List<Block>, typography: MarkdownTypography, settings: AnnotatorSettings, spacing: Int
): Array<IntSize?> = withContext(Dispatchers.Default) {
    val measurer = TextMeasurer(resolver, density, direction, cacheSize = 0)
    val bounds = Constraints(maxWidth = width)
    val sizes = arrayOfNulls<IntSize>(blocks.size)
    for (index in 1 until blocks.lastIndex) {
        ensureActive()
        val nodes = blocks[index].nodes
        if (blocks[index].complex) {
            // 屏外复杂块先按原文排版预留空间，进入预加载范围后用组件实测尺寸替换。
            val node = nodes.single()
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
            val body = if (node.type == Elements.PARAGRAPH) node else node.children.firstOrNull {
                it.type == MarkdownTokenTypes.ATX_CONTENT || it.type == MarkdownTokenTypes.SETEXT_CONTENT
            } ?: node
            val annotated = text.buildMarkdownAnnotatedString(body, nodeStyle, settings)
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
internal fun MarkdownBlocks(
    state: State.Success, components: MarkdownComponents, modifier: Modifier, style: TextStyle, cache: RenderCache?,
    height: MessageHeight?, onReady: (() -> Unit)?
) {
    val typography = LocalMarkdownTypography.current
    val blocks = remember(state) { state.blocks(typography) }
    BoxWithConstraints(modifier) {
        val input = layoutInput(state.content, constraints.maxWidth, style, LocalMarkdownImages.current)
        var measured by remember(cache, input) { mutableStateOf(cache?.markdownSizes?.get(input)) }
        // 同一篇正文改变窗口宽度或字号时，继续使用上一次的尺寸，避免滚动范围归零。
        var previous by remember(state.content) { mutableStateOf<Array<IntSize?>?>(null) }
        if (measured == null) {
            val settings = annotatorSettings()
            val spacing = with(input.density) { LocalMarkdownPadding.current.block.roundToPx() }
            LaunchedEffect(cache, input) {
                suspend fun measure(): Array<IntSize?> {
                    val start = TimeSource.Monotonic.markNow()
                    val result = input.measureParagraphs(blocks, typography, settings, spacing)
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
        // 定位回调会激活视口中部的分块，等这些分块组合后再撤下流式内容。
        var positioned by remember(state.content) { mutableStateOf(false) }
        if (onReady != null && positioned) SideEffect(onReady)
        val viewport = LocalWindowInfo.current.containerSize.height
        val edges = remember(sizes, viewport) {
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
        val placement = if (onReady != null && !positioned) Modifier.onGloballyPositioned { positioned = true } else Modifier
        Column(placement.messageHeight(height, ready = measured != null)) {
            for ((index, block) in blocks.withIndex()) {
                val size = sizes[index]
                var nearby by remember(state.content) { mutableStateOf(size == null || edges[index]) }
                val position = Modifier.onGloballyPositioned {
                    val top = it.positionInRoot().y
                    val height = it.findRootCoordinates().size.height
                    nearby = top < 2 * height && top + it.size.height > -height
                }
                if (nearby || size == null) {
                    Column(position.onSizeChanged { measured?.set(index, it) }) {
                        block.nodes.forEach { MarkdownElement(it, components, state.content) }
                    }
                } else {
                    Spacer(position.size(with(input.density) { size.width.toDp() }, with(input.density) { size.height.toDp() }))
                }
            }
        }
    }
}
