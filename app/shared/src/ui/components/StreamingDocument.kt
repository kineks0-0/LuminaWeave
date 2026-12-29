package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.compositionLocalOf
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import io.github.kineks0_0.luminaweave.domain.chat.fenceLanguage
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.LeafASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.parser.EmptyStreamingMarkdownFile

internal class MessageFence(
    val offset: Int, val language: String?, val start: Int, val end: Int, val closed: Boolean, val streaming: Boolean
)

internal val LocalMessageFences = compositionLocalOf<Map<Int, MessageFence>> { emptyMap() }

// 预览和定稿共用同一份围栏边界。组件只需读取已播放至的位置。
internal class MarkdownDocument(val state: State, streaming: Boolean = false) {
    private val blocks get() = (state as? State.Success)?.node?.children.orEmpty()

    // 追加分隔行等语法后，只有原来已经上屏的那部分需要从文字切换到组件。
    fun recognized(previous: MarkdownDocument?, visible: Int): IntRange? {
        if (this === previous) return null
        val block = blocks.lastOrNull { it.startOffset < visible && it.type != MarkdownTokenTypes.EOL } ?: return null
        if (block.type == MarkdownElementTypes.PARAGRAPH) return null
        val before = previous?.blocks?.lastOrNull { it.startOffset <= block.startOffset }
        if (before?.type == block.type) return null
        return block.startOffset until minOf(visible, block.endOffset)
    }

    val fences = buildMap {
        if (state !is State.Success || '`' !in state.content && '~' !in state.content) return@buildMap
        fun visit(node: ASTNode) {
            if (node.type != MarkdownElementTypes.CODE_FENCE) {
                node.children.forEach(::visit)
                return
            }
            val language = node.fenceLanguage(state.content)
            val start = node.children.firstOrNull { it.type == MarkdownTokenTypes.EOL }?.endOffset ?: node.endOffset
            val close = node.children.lastOrNull()?.takeIf { it.type == MarkdownTokenTypes.CODE_FENCE_END }
            put(node.startOffset, MessageFence(node.startOffset, language, start, close?.startOffset ?: node.endOffset,
                closed = close != null, streaming = streaming))
        }
        visit(state.node)
    }
}

// 解析器仅由当前消息的后台任务持有。children 是本次追加后的稳定节点和未完成尾部的副本。
internal class StreamingDocument {
    // 没有引用定义时共用空链接表，避免每次追加都使整棵 Markdown 组件树失效。
    private val emptyLinks = ReferenceLinkHandlerImpl()
    private var parser = EmptyStreamingMarkdownFile()
    private var previous = ""

    fun parse(source: String): State.Success? {
        val text = streamingInput(source)
        if (!text.startsWith(previous)) parser = EmptyStreamingMarkdownFile()
        parser.append(text.substring(parser.endOffset))
        previous = text
        val nodes = parser.children
        // 引用式链接需要用整篇文档的定义表，和定稿走同一个链接解析器。
        if (nodes.any { it.type == MarkdownElementTypes.LINK_DEFINITION }) {
            return parseMarkdown(text) as? State.Success
        }
        val root = object : ASTNode {
            override val type = MarkdownElementTypes.MARKDOWN_FILE
            override val startOffset = 0
            override val endOffset = text.length
            override val parent = null
            override val children = nodes
        }
        return State.Success(root, text, linksLookedUp = false, referenceLinkHandler = emptyLinks)
    }
}

// 可见边界最多穿过一个子节点。保留前面的节点身份，不重新解析前缀。
internal fun ASTNode.visibleTo(end: Int): ASTNode {
    if (end >= endOffset) return this
    val source = this
    // 链接和图片只显示已经播放到的标签，地址完整时才交给可交互组件。
    val link = when (type) {
        MarkdownElementTypes.IMAGE -> children.lastOrNull()
        MarkdownElementTypes.INLINE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK,
        MarkdownElementTypes.FULL_REFERENCE_LINK -> this
        else -> null
    }
    val label = link?.children?.firstOrNull {
        it.type == MarkdownElementTypes.LINK_TEXT || it.type == MarkdownElementTypes.LINK_LABEL
    }
    val closing = when (type) {
        MarkdownElementTypes.CODE_SPAN -> 1
        GFMElementTypes.HIGHLIGHT -> 2
        else -> 0
    }
    return object : ASTNode by source {
        override val endOffset = end
        override val type = if (link == null) source.type else MarkdownElementTypes.PARAGRAPH
        override val children = buildList {
            val nodes = if (link == null) source.children else label?.children.orEmpty().drop(1).dropLast(1)
            for (index in 0 until nodes.size - closing) {
                val child = nodes[index]
                if (child.startOffset >= end) break
                if (child.type == MarkdownTokenTypes.CODE_FENCE_END && child.endOffset > end) break
                add(child.visibleTo(end))
            }
            // 渲染库会剥去成对的起止标记。收尾标记不占用当前帧的可见范围。
            for (marker in nodes.takeLast(closing)) add(LeafASTNode(marker.type, end, end))
        }
    }
}
