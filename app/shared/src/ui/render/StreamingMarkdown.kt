package io.github.kineks0_0.luminaweave.ui.render

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.elements.LocalTableRowIndex
import com.mikepenz.markdown.compose.elements.MarkdownCodeBackground
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.render.animation.FadeStreamingText
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.render.animation.ReplyTransition
import io.github.kineks0_0.luminaweave.ui.theme.Spacing
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

internal val LocalBlockScrolls = staticCompositionLocalOf<MutableMap<Pair<Int, Int>, ScrollState>?> { null }
internal val LocalRevealStart = compositionLocalOf<Int?> { null }

@Composable
internal fun StreamingMarkdown(
    document: MarkdownDocument, text: String, style: TextStyle, offset: Int, end: Int, previous: Int,
    revision: Int, transition: ReplyTransition?
) {
    if (end <= 0) return
    MarkdownContent(document, text, Modifier, style, LocalRenderCache.current) { state, elements, body ->
        Column(body) {
            for (node in state.node.children) {
                if (node.startOffset >= end) break
                // 顶层换行只占块间距，无需登记文字过渡区域。
                if (node.type == MarkdownTokenTypes.EOL) {
                    Spacer(Modifier.height(LocalMarkdownPadding.current.block))
                    continue
                }
                val limit = minOf(node.endOffset, end)
                key(node.startOffset) {
                    // 稳定节点沿用对应的正文，尾部追加不触发前面已排完的表格和引用重组。
                    val source = remember(node) { state.content }
                    val start = remember(revision, node.type) { previous }
                    StreamingBlock(node, source, elements, limit, start, offset, transition)
                }
            }
        }
    }
}

@Composable
private fun StreamingBlock(
    node: ASTNode, source: String, elements: MarkdownComponents, end: Int, start: Int,
    offset: Int, transition: ReplyTransition?
) {
    val region = transition?.region(offset + node.startOffset)
    Column(region?.modifier ?: Modifier) {
        CompositionLocalProvider(LocalRevealStart provides start) {
            if (node.type == GFMElementTypes.TABLE) {
                Spacer(Modifier.height(LocalMarkdownPadding.current.block))
                MessageTable(source, node, end)
            } else {
                val visible = remember(node, end) { node.visibleTo(end) }
                val heading = if (node.type == MarkdownElementTypes.PARAGRAPH) null
                    else LocalMarkdownTypography.current.styleFor(node)
                if (heading == null) MarkdownElement(visible, elements, source)
                else {
                    Spacer(Modifier.height(LocalMarkdownPadding.current.block))
                    MarkdownBlockText(source, visible.textNode(), heading, Modifier.semantics { heading() })
                }
            }
        }
    }
}

// 已显示的文字转入结构化组件时沿用原进度，新增字形复用正文的渐显与模糊动画。
@Composable
internal fun RevealText(text: AnnotatedString, offset: Int, style: TextStyle) {
    val animation = LocalStreamingAnimation.current
    val scale = LocalMotionScale.current
    val previous = LocalRevealStart.current?.let { (it - offset).coerceIn(0, text.length) } ?: text.length
    if (scale <= 0 || previous == text.length ||
        animation != StreamingAnimation.Fade && animation != StreamingAnimation.Blur) {
        BasicText(text, style = style)
    } else {
        FadeStreamingText(text, offset, previous, 0, text.length, style, scale,
            animation == StreamingAnimation.Blur, {}, cursor = false)
    }
}

// 横向阅读位置属于列表项。预览和定稿按正文分段与区块起点共享，独立插件沿用自己的滚动状态。
@Composable
private fun blockScroll(offset: Int): ScrollState? {
    val scrolls = LocalBlockScrolls.current ?: return null
    val key = LocalMessageSegment.current to offset
    return if (LocalRevealStart.current == null) scrolls[key] else scrolls.getOrPut(key) { ScrollState(0) }
}

@Composable
internal fun MessageCode(fence: MessageFence, source: String, style: TextStyle) {
    val text = remember(source) { AnnotatedString(source.replaceIndent()) }
    MarkdownCodeBackground(
        color = LocalMarkdownColors.current.codeBackground,
        shape = RoundedCornerShape(LocalMarkdownDimens.current.codeBackgroundCornerSize),
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.Sm.size),
        language = fence.language
    ) {
        val scroll = blockScroll(fence.offset) ?: rememberScrollState()
        Box(Modifier.horizontalScroll(scroll).padding(LocalMarkdownPadding.current.codeBlock)) {
            RevealText(text, fence.start, style)
        }
    }
}

@Composable
internal fun MessageTable(text: String, node: ASTNode, visible: Int = node.endOffset) {
    val columns = remember(node) {
        node.children.first { it.type == GFMElementTypes.HEADER }.children.count { it.type == GFMTokenTypes.CELL }
    }
    // 表头决定列宽。只把当前可见的行交给表格，无障碍行数与画面同步。
    val next = if (visible == node.endOffset) -1 else node.children.indexOfFirst {
        it.type == GFMElementTypes.ROW && it.startOffset >= visible
    }
    val table = remember(node, next) {
        if (next < 0) node else object : ASTNode by node {
            override val children = node.children.take(next)
        }
    }
    val preview = LocalRevealStart.current != null
    @Composable fun body() = MarkdownTable(
        text, table, LocalMarkdownTypography.current.table,
        headerBlock = { source, row, width, style ->
            if (preview) MessageRow(source, row, columns, minOf(visible, row.endOffset), width, style.copy(fontWeight = FontWeight.Bold), 0)
            else MarkdownTableHeader(source, row, width, style, maxLines = Int.MAX_VALUE)
        },
        rowBlock = { source, row, width, style ->
            if (preview || row.children.count { it.type == GFMTokenTypes.CELL } < columns) {
                MessageRow(source, row, columns, minOf(visible, row.endOffset), width, style, LocalTableRowIndex.current)
            } else MarkdownTableRow(source, row, width, style, maxLines = Int.MAX_VALUE)
        }
    )
    val scroll = blockScroll(node.startOffset) ?: return body()
    val dimensions = LocalMarkdownDimens.current
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(dimensions.tableCornerSize))
        .horizontalScroll(scroll).width(dimensions.tableCellWidth * columns)) { body() }
}

@Composable
private fun MessageRow(
    source: String, row: ASTNode, columns: Int, visible: Int, width: Dp, style: TextStyle, index: Int
) {
    val cells = remember(row) { row.children.filter { it.type == GFMTokenTypes.CELL } }
    val settings = annotatorSettings()
    val padding = LocalMarkdownDimens.current.tableCellPadding
    Row(Modifier.widthIn(min = width), verticalAlignment = Alignment.CenterVertically) {
        // 半行也按表头分配宽度，尚未到达的列没有文本或无障碍节点。
        repeat(columns) { column ->
            val cell = cells.getOrNull(column)
            val body = Modifier.weight(1f).padding(padding)
            if (cell == null || cell.startOffset >= visible) Spacer(body)
            else Column(body.semantics {
                if (index == 0) heading()
                collectionItemInfo = CollectionItemInfo(index, 1, column, 1)
            }) {
                val end = minOf(visible, cell.endOffset)
                val slice = remember(cell, end) { cell.visibleTo(end) }
                val text = remember(slice, style, settings) {
                    // 沿用定稿的排版，颜色由底层文字提供，避免覆盖模糊渐显的透明度。
                    source.buildMarkdownAnnotatedString(slice, style.copy(color = Color.Unspecified), settings)
                }
                if (text.needsInlineContent()) MarkdownTableBasicText(source, slice, style, maxLines = Int.MAX_VALUE)
                else RevealText(text, slice.startOffset, style)
            }
        }
    }
}
