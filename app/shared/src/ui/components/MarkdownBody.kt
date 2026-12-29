package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import com.mikepenz.markdown.compose.elements.MarkdownText
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import com.mikepenz.markdown.compose.LocalMarkdownAnimations
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Scale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import com.mikepenz.markdown.annotator.AnnotatorSettings
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.coil3.Coil3ImageTransformerImpl
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.model.State as MarkdownState
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

internal val LocalMarkdownImages = compositionLocalOf { true }

private class RemoteImages(private val width: Int, private val cache: RenderCache?, private val height: MessageHeight?) : ImageTransformer by Coil3ImageTransformerImpl {
    override fun placeholderConfig(
        link: String, density: Density, containerSize: Size, imageWidth: ImageWidth, imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?
    ) = Coil3ImageTransformerImpl.placeholderConfig(link, density, containerSize, imageWidth,
        if (imageSize.isSpecified) imageSize else cache?.imageSizes?.prepared(link) ?: imageSize, imageSizeChanged)

    @Composable
    override fun transform(link: String): ImageData? {
        if (!link.startsWith("https://", true) && !link.startsWith("http://", true)) return null
        val context = LocalPlatformContext.current
        val request = remember(context, link, width) {
            ImageRequest.Builder(context).data(link).size(width).scale(Scale.FIT).build()
        }
        val painter = rememberAsyncImagePainter(request)
        val size = intrinsicSize(painter)
        if (size.isSpecified && size.width > 0 && size.height > 0) {
            if (cache != null && cache.imageSizes.prepared(link) != size) LaunchedEffect(cache, link, size) {
                cache.imageSizes.store(link, size, 0)
            }
            return ImageData(painter)
        }
        height?.pendingSize()
        val known = cache?.imageSizes?.prepared(link)
        val max = with(LocalDensity.current) { known?.width?.toDp() } ?: ImageTransformer.DEFAULT_IMAGE_SIDE_LENGTH_DP.dp
        return ImageData(painter, Modifier.widthIn(max = max).aspectRatio(if (known == null) 1f else known.width / known.height))
    }
}

internal fun ASTNode.extraParagraph() = type == MarkdownElementTypes.PARAGRAPH &&
    startOffset > 0 && parent?.type == MarkdownElementTypes.MARKDOWN_FILE

// 正文字号和字距由 TextStyle 提供，行内只叠加 Markdown 标注。
internal fun String.paragraphText(node: ASTNode, settings: AnnotatorSettings) = buildAnnotatedString {
    buildMarkdownAnnotatedString(this@paragraphText, node, settings)
}

internal fun AnnotatedString.needsInlineContent() =
    getLinkAnnotations(0, length).isNotEmpty() || getStringAnnotations(0, length).isNotEmpty()

@Composable
internal fun MarkdownBlockText(content: String, node: ASTNode, style: TextStyle, modifier: Modifier) {
    val settings = annotatorSettings()
    // 稳定节点在追加时仍指向同一段文字，只重建发生变化的行内样式。
    val text = remember(node, settings) { content.paragraphText(node, settings) }
    when {
        text.needsInlineContent() -> MarkdownText(text, node, modifier, style, sourceContent = content)
        LocalRevealStart.current != null -> Box(modifier) { RevealText(text, node.startOffset, style) }
        else -> MarkdownBasicText(text, style, LocalMarkdownAnimations.current.animateTextSize(modifier))
    }
}

private val messageMarkdownComponents = markdownComponents(
    codeFence = { model ->
        val blocks = LocalMessageBlocks.current
        val node = model.node
        val fence = LocalMessageFences.current[node.startOffset]
        if (fence != null && node.endOffset >= fence.start) {
            val source = model.content.substring(fence.start, minOf(node.endOffset, fence.end))
            if (blocks != null && fence.language == blocks.plugin.language) blocks.Render(fence, source.trimEnd())
            else MessageCode(fence, source, model.typography.code)
        }
    },
    paragraph = { model ->
        val gap = if (model.node.extraParagraph()) LocalParagraphGap.current else 0
        MarkdownBlockText(model.content, model.node, model.typography.paragraph, Modifier.padding(top = gap.dp))
    },
    table = { model -> MessageTable(model.content, model.node) },
    custom = { type, model ->
        // 未交给酒馆前端的 HTML 块仍按原文显示。
        if (type == MarkdownElementTypes.HTML_BLOCK) {
            Text(model.content.substring(model.node.startOffset, model.node.endOffset), style = model.typography.text)
        }
    }
)

private val noImages = NoOpImageTransformerImpl()
private val messageAnnotator = markdownAnnotator(markdownAnnotatorConfig(eolAsNewLine = true))

// 常见标点不应让纯文本跳过长消息的分段绘制。
private val markdownBlock = Regex("""(?m)^(?:\t| {4}| {0,3}(?:>|#{1,6}(?:\s|$)|(?:[-+*]|\d{1,9}[.)])[ \t]|---+[ \t]*$|=+[ \t]*$))""")
private val markdownInline = Regex("""[*_`\[|]|~~|<[^>\n]+>|(?i:https?://|www\.)|\\[\p{Punct}]""")

internal fun hasMarkdown(text: String) =
    markdownBlock.containsMatchIn(text) || markdownInline.containsMatchIn(text)

internal fun plainPrefix(text: String): String {
    val block = markdownBlock.find(text)?.range?.first ?: text.length
    val inline = markdownInline.find(text)?.range?.first ?: text.length
    val end = minOf(block, inline)
    return text.take(if (text.getOrNull(end) == '[' && text.getOrNull(end - 1) == '!') end - 1 else end).trimEnd()
}

private val excerptSettings = DefaultAnnotatorSettings(
    TextLinkStyles(), SpanStyle(fontFamily = FontFamily.Monospace), messageAnnotator, highlightSpanStyle = SpanStyle()
)

internal fun markdownExcerpt(text: String): String {
    if (!hasMarkdown(text)) return text
    val lines = mutableListOf<String>()
    fun visit(node: ASTNode) {
        if (lines.size >= 2) return
        when (node.type) {
            MarkdownElementTypes.PARAGRAPH, MarkdownTokenTypes.ATX_CONTENT,
            MarkdownTokenTypes.SETEXT_CONTENT, GFMTokenTypes.CELL -> {
                val line = text.buildMarkdownAnnotatedString(node, TextStyle.Default, excerptSettings).text.trim()
                if (line.isNotEmpty()) lines.add(line)
            }
            MarkdownTokenTypes.CODE_FENCE_CONTENT, MarkdownTokenTypes.CODE_LINE ->
                lines.add(text.substring(node.startOffset, node.endOffset))
            else -> node.children.forEach { visit(it) }
        }
    }
    val parser = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
    visit(parser.buildMarkdownTreeFromString(text as CharSequence))
    return lines.joinToString("\n").ifEmpty { text }
}

@Composable
private fun bodyTypography(style: TextStyle, compactHeadings: Boolean = false) = markdownTypography(
    text = style, paragraph = style, list = style, ordered = style, bullet = style, quote = style,
    h1 = if (compactHeadings) DetailTitleStyle else PageTitleStyle,
    h2 = if (compactHeadings) SubheadingStyle else RoleNameStyle,
    h3 = if (compactHeadings) SubheadingStyle else DetailTitleStyle,
    h4 = SubheadingStyle, h5 = SubheadingStyle, h6 = SubheadingStyle,
    code = style.copy(fontFamily = FontFamily.Monospace)
)

@Composable
private fun WithImages(text: String, modifier: Modifier, cache: RenderCache?, height: MessageHeight?, content: @Composable (Modifier, ImageTransformer) -> Unit) {
    if ("![" !in text || !LocalMarkdownImages.current) {
        content(modifier, noImages)
        return
    }
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        content(Modifier, remember(width, cache, height) { RemoteImages(width, cache, height) })
    }
}

private val tableSeparator = Regex("""\|(?:[ \t]*:?-+:?[ \t]*\|)+""")
private val nextSeparator = Regex("""(?:[ \t\r]*\n)+ {0,3}${tableSeparator.pattern}[ \t\r]*(?:\n|$)""")
private val blankBeforeRow = Regex("""\n[ \t\r]*\n {0,3}\|""")

// 部分模型在表格行间插入空行。用等长空格替换多余换行，保留逐字动画的原文下标。
internal fun tableDisplayText(source: String): String {
    if ('|' !in source || !blankBeforeRow.containsMatchIn(source)) return source
    val result = StringBuilder(source)
    var previousEnd = -1
    var inTable = false
    var fence: String? = null
    var start = 0
    while (start < source.length) {
        val end = source.indexOf('\n', start).let { if (it < 0) source.length else it }
        val line = source.substring(start, end).trim()
        when {
            fence != null -> if (line.startsWith(fence) && line.all { it == line.first() }) fence = null
            line.isEmpty() -> Unit
            line.startsWith('|') && (line.endsWith('|') || inTable && end == source.length) && !source.startsWith("    ", start) -> {
                if (inTable && start > previousEnd + 1 && nextSeparator.matchesAt(source, end)) {
                    inTable = false
                } else if (previousEnd >= 0 && (inTable || tableSeparator.matches(line))) {
                    inTable = true
                    for (i in previousEnd until start - 1) result[i] = ' '
                }
                previousEnd = end
            }
            else -> {
                previousEnd = -1
                inTable = false
                if (line.startsWith("```") || line.startsWith("~~~")) fence = line.takeWhile { it == line.first() }
            }
        }
        start = end + 1
    }
    return result.toString()
}

@Composable
internal fun MarkdownBody(
    text: String, modifier: Modifier, style: TextStyle, cache: RenderCache? = LocalRenderCache.current,
    height: MessageHeight? = null, compactHeadings: Boolean = false,
    firstLineAction: (@Composable () -> Unit)? = null, behindPreview: Boolean = false,
    document: MarkdownDocument? = null, onReady: (() -> Unit)? = null
) {
    val parsed = document ?: markdownState(cache, text).value
    if (parsed == null || height?.preparing == true) {
        Spacer(modifier.messageHeight(height, ready = false).height(24.dp))
        return
    }
    MarkdownContent(parsed, text, modifier, style, cache, height, compactHeadings, onReady) { state, elements, body ->
        if (state.needsViewport || firstLineAction != null || height?.cardLanguage != null) {
            MarkdownBlocks(state, elements, body, style, cache, height, onReady, firstLineAction, behindPreview)
        } else {
            MarkdownSuccess(state, elements, body.messageHeight(height, ready = true))
            if (onReady != null) SideEffect(onReady)
        }
    }
}

@Composable
internal fun MarkdownContent(
    document: MarkdownDocument, text: String, modifier: Modifier, style: TextStyle, cache: RenderCache?,
    height: MessageHeight? = null, compactHeadings: Boolean = false, onReady: (() -> Unit)? = null,
    content: @Composable (MarkdownState.Success, MarkdownComponents, Modifier) -> Unit
) {
    WithImages(text, modifier, cache, height) { layout, images ->
        Markdown(
            state = document.state,
            modifier = layout,
            typography = bodyTypography(style, compactHeadings),
            colors = markdownColor(text = style.color.takeOrElse { LocalContentColor.current }),
            imageTransformer = images,
            components = messageMarkdownComponents,
            annotator = messageAnnotator,
            success = { state, elements, body ->
                CompositionLocalProvider(LocalMessageFences provides document.fences) { content(state, elements, body) }
            },
            error = {
                Text(text, it, style = style)
                if (onReady != null) SideEffect(onReady)
            }
        )
    }
}

// 表格行后的换行可能属于行间空白，等下一行完成再决定是否保留。
internal fun streamingInput(complete: String): String {
    if ('|' !in complete) return complete
    val end = complete.indexOfLast { !it.isWhitespace() }
    val input = if (end >= 0 && complete[end] == '|') complete.substring(0, end + 1) else complete
    return tableDisplayText(input)
}
