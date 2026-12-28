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
import com.mikepenz.markdown.model.State as MarkdownState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Scale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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

private class RemoteImages(private val width: Int, private val cache: RenderCache?) : ImageTransformer by Coil3ImageTransformerImpl {
    override fun placeholderConfig(
        link: String, density: Density, containerSize: Size, imageWidth: ImageWidth, imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?
    ) = Coil3ImageTransformerImpl.placeholderConfig(link, density, containerSize, imageWidth,
        if (imageSize.isSpecified) imageSize else cache?.imageSizes?.get(link) ?: imageSize, imageSizeChanged)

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
            if (cache != null && cache.imageSizes[link] != size) LaunchedEffect(cache, link, size) {
                cache.imageSizes.store(link, size, 0)
            }
            return ImageData(painter)
        }
        val known = cache?.imageSizes?.get(link)
        val max = with(LocalDensity.current) { known?.width?.toDp() } ?: ImageTransformer.DEFAULT_IMAGE_SIDE_LENGTH_DP.dp
        return ImageData(painter, Modifier.widthIn(max = max).aspectRatio(if (known == null) 1f else known.width / known.height))
    }
}

internal fun ASTNode.extraParagraph() = type == MarkdownElementTypes.PARAGRAPH &&
    startOffset > 0 && parent?.type == MarkdownElementTypes.MARKDOWN_FILE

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
        val text = model.content.buildMarkdownAnnotatedString(model.node, style, annotatorSettings())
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
private fun WithImages(text: String, modifier: Modifier, cache: RenderCache?, content: @Composable (Modifier, ImageTransformer) -> Unit) {
    if ("![" !in text || !LocalMarkdownImages.current) {
        content(modifier, noImages)
        return
    }
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        content(Modifier, remember(width, cache) { RemoteImages(width, cache) })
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

internal suspend fun prepareMarkdown(text: String, cache: RenderCache?): MarkdownState {
    suspend fun parse(): MarkdownState {
        val start = TimeSource.Monotonic.markNow()
        val result = withContext(Dispatchers.Default) { parseMarkdown(tableDisplayText(text)) }
        if (result is MarkdownState.Success) cache?.markdown?.store(text, result, start.elapsedNow().inWholeNanoseconds)
        return result
    }
    return cache?.markdown?.load(text) { parse() } ?: parse()
}

@Composable
internal fun MarkdownBody(
    text: String, modifier: Modifier, style: TextStyle, cache: RenderCache? = LocalRenderCache.current,
    height: MessageHeight? = null, compactHeadings: Boolean = false,
    firstLineAction: (@Composable () -> Unit)? = null, behindPreview: Boolean = false, onReady: (() -> Unit)? = null
) {
    var state by remember(cache, text) { mutableStateOf<MarkdownState?>(cache?.markdown?.get(text)) }
    val parsed = state
    if (parsed == null) {
        Spacer(modifier.messageHeight(height, ready = false).height(24.dp))
        LaunchedEffect(cache, text) { state = prepareMarkdown(text, cache) }
        return
    }
    WithImages(text, modifier, cache) { layout, images ->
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
                    // 从首次实测开始过渡，异步解析的占位高度不参与动画。
                    val block = if (height != null) body.blockTransition() else body
                    MarkdownSuccess(document, elements, block.messageHeight(height, ready = true))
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

// 按可见的完整行追加，逐字动画继续使用整条消息的字符位置。
@Composable
internal fun StreamingMarkdownPrefix(text: String, visible: Int, style: TextStyle): Int {
    val lastBreak = text.lastIndexOf('\n', visible - 1)
    if (lastBreak < 0) return 0
    val complete = remember(text, lastBreak) { text.substring(0, lastBreak + 1) }
    val current by rememberUpdatedState(complete)
    val prepared by produceState<Pair<String, String>?>(null) {
        snapshotFlow { current }.collect { source ->
            value = withContext(Dispatchers.Default) {
                if (hasMarkdown(source)) source to streamingInput(source) else null
            }
        }
    }
    val (source, input) = prepared ?: return 0
    if (!complete.startsWith(source)) return 0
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
    WithImages(input, Modifier, LocalRenderCache.current) { layout, images ->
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
