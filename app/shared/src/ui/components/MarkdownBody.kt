package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownText
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import com.mikepenz.markdown.compose.LocalMarkdownAnimations
import io.github.kineks0_0.luminaweave.domain.chat.matchesFence
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Scale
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
import com.mikepenz.markdown.compose.StreamingMarkdownSuccess
import com.mikepenz.markdown.compose.MarkdownSuccess
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageBlockSize
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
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

private val components = markdownComponents(
    codeFence = { model ->
        val blocks = LocalMessageBlocks.current
        val node = model.node
        if (blocks != null && node.matchesFence(model.content, blocks.plugin.language)) {
            val closed = node.children.lastOrNull()?.type == MarkdownTokenTypes.CODE_FENCE_END
            val start = node.children.firstOrNull { it.type == MarkdownTokenTypes.EOL }?.endOffset ?: node.endOffset
            val end = if (closed) node.children.last().startOffset else node.endOffset
            blocks.Render(node.startOffset, model.content.substring(start, end).trimEnd(), closed)
        } else MarkdownCodeFence(model.content, node, model.typography.code)
    },
    paragraph = { model ->
        val gap = if (model.node.extraParagraph()) LocalParagraphGap.current else 0
        val style = model.typography.paragraph
        val modifier = Modifier.padding(top = gap.dp)
        val text = model.content.paragraphText(model.node, annotatorSettings())
        // 只有链接和行内内容需要额外的交互节点或图片尺寸状态。
        if (text.getLinkAnnotations(0, text.length).isEmpty() && text.getStringAnnotations(0, text.length).isEmpty()) {
            MarkdownBasicText(text, style, LocalMarkdownAnimations.current.animateTextSize(modifier))
        } else MarkdownText(text, model.node, modifier, style, sourceContent = model.content)
    },
    table = { model ->
        MarkdownTable(
            model.content, model.node, model.typography.table,
            headerBlock = { text, node, width, style ->
                MarkdownTableHeader(text, node, width, style, maxLines = Int.MAX_VALUE)
            },
            rowBlock = { text, node, width, style ->
                MarkdownTableRow(text, node, width, style, maxLines = Int.MAX_VALUE)
            }
        )
    },
    custom = { type, model ->
        // 未交给酒馆前端的 HTML 块仍按原文显示。
        if (type == MarkdownElementTypes.HTML_BLOCK) {
            Text(model.content.substring(model.node.startOffset, model.node.endOffset), style = model.typography.text)
        }
    }
)

private val noImages = NoOpImageTransformerImpl()
private val annotator = markdownAnnotator(markdownAnnotatorConfig(eolAsNewLine = true))

// 常见标点不应让纯文本跳过长消息的分段绘制。
private val markdownBlock = Regex("""(?m)^(?:\t| {4}| {0,3}(?:>|#{1,6}(?:\s|$)|(?:[-+*]|\d{1,9}[.)])[ \t]|---+[ \t]*$|=+[ \t]*$))""")
private val markdownInline = Regex("""[*_`\[|]|~~|<[^>\n]+>|(?i:https?://|www\.)|\\[\p{Punct}]""")

internal fun hasMarkdown(text: String) =
    markdownBlock.containsMatchIn(text) || markdownInline.containsMatchIn(text)

private val excerptSettings = DefaultAnnotatorSettings(
    TextLinkStyles(), SpanStyle(fontFamily = FontFamily.Monospace), annotator, highlightSpanStyle = SpanStyle()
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
            line.startsWith('|') && line.endsWith('|') && !source.startsWith("    ", start) -> {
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
    firstLineAction: (@Composable () -> Unit)? = null, behindPreview: Boolean = false, onReady: (() -> Unit)? = null
) {
    val state by markdownState(cache, text)
    val parsed = state
    if (parsed == null || height?.preparing == true) {
        Spacer(modifier.messageHeight(height, ready = false).height(24.dp))
        return
    }
    WithImages(text, modifier, cache, height) { layout, images ->
        Markdown(
            state = parsed,
            modifier = layout,
            typography = bodyTypography(style, compactHeadings),
            colors = markdownColor(text = style.color.takeOrElse { LocalContentColor.current }),
            imageTransformer = images,
            components = components,
            annotator = annotator,
            success = { document, elements, body ->
                if (text.length > MessageBlockSize || firstLineAction != null || height?.cardLanguage != null) {
                    MarkdownBlocks(document, elements, body, style, cache, height, onReady, firstLineAction, behindPreview)
                } else {
                    MarkdownSuccess(document, elements, body.messageHeight(height, ready = true))
                    if (onReady != null) SideEffect(onReady)
                }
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

// 同一批流式正文分帧显示时，只在本帧新增的字符中找换行。
private class VisibleLines(private val text: String) {
    private var scanned = 0
    private var lastBreak = -1

    fun update(visible: Int): Int {
        if (scanned == 0 || visible < scanned) lastBreak = text.lastIndexOf('\n', visible - 1)
        else for (i in visible - 1 downTo scanned) if (text[i] == '\n') {
            lastBreak = i
            break
        }
        scanned = visible
        return lastBreak
    }
}

private class MarkdownPrefix(val source: String, val end: Int, val input: String)

// 按可见的完整行追加，逐字动画继续使用整条消息的字符位置。
@Composable
internal fun StreamingMarkdownPrefix(text: String, visible: Int, style: TextStyle): Int {
    val lastBreak = remember(text) { VisibleLines(text) }.update(visible)
    if (lastBreak < 0) return 0
    val current by rememberUpdatedState(remember(text, lastBreak) { text to (lastBreak + 1) })
    val prepared by produceState<MarkdownPrefix?>(null) {
        var previous = ""
        var consumed = 0
        var markdown = false
        var table = false
        snapshotFlow { current }.collect { (source, end) ->
            value = withContext(Dispatchers.Default) {
                val append = end >= consumed && (source === previous || source.regionMatches(0, previous, 0, consumed))
                if (append && end == consumed) return@withContext value
                val start = if (append) consumed else 0
                val added = source.substring(start, end)
                markdown = append && markdown || hasMarkdown(added)
                table = append && table || '|' in added
                previous = source
                consumed = end
                if (!markdown) return@withContext null
                val complete = if (start == 0) added else source.substring(0, end)
                MarkdownPrefix(source, end, if (table) streamingInput(complete) else complete)
            }
        }
    }
    val lines = prepared ?: return 0
    val matches = remember(text, lines) { text === lines.source || text.regionMatches(0, lines.source, 0, lines.end) }
    if (lines.end > visible || !matches) return 0
    val input = lines.input
    var revision by remember { mutableIntStateOf(0) }
    val stream = key(revision) { rememberStreamingMarkdownState() }
    val snapshot by key(stream) { stream.snapshot.collectAsState() }
    if (stream.content.length > visible || !remember(input, stream) { input.startsWith(stream.content) }) {
        // 显示正则可能替换前文，追加式解析器需要从新文本开始。
        SideEffect { revision++ }
        return 0
    }
    if (input.length > stream.content.length) {
        LaunchedEffect(stream, input) { stream.append(input.substring(stream.content.length)) }
    }
    // 解析器会把整张表留在末尾等待更多行。表头和分隔行确认后，已写完的行可以先排版。
    val language = LocalMessageBlocks.current?.plugin?.language
    val prefix = remember(snapshot, language) {
        val tail = snapshot.unstableAstTail
        val lastBlock = if (language == null) -1 else tail.indexOfLast { it.matchesFence(stream.content, language) }
        snapshot.stableAst + tail.take(lastBlock + 1) + tail.drop(lastBlock + 1).takeWhile {
            it.type == GFMElementTypes.TABLE || it.type == MarkdownTokenTypes.EOL
        }
    }
    if (prefix.isEmpty()) return 0
    WithImages(input, Modifier, LocalRenderCache.current, null) { layout, images ->
        Markdown(
            streamingMarkdownState = stream,
            modifier = layout,
            typography = bodyTypography(style),
            colors = markdownColor(text = style.color.takeOrElse { LocalContentColor.current }),
            imageTransformer = images,
            components = components,
            annotator = annotator
        ) { _, components, modifier ->
            StreamingMarkdownSuccess(stream, StreamingMarkdownState.Snapshot(prefix, emptyList()), components, modifier)
        }
    }
    // 未闭合的交互块由 SDK 逐行绘制，避免在下方重复显示尚未完成的一行源码。
    val last = prefix.last()
    if (language != null && last.matchesFence(stream.content, language) &&
        last.children.last().type != MarkdownTokenTypes.CODE_FENCE_END) return visible
    return last.endOffset
}
