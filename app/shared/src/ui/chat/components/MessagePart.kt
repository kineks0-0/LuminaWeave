package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.*
import com.mikepenz.markdown.model.State as MarkdownState
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.DisplayOffsets
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageDisplay.Prepared
import io.github.kineks0_0.luminaweave.ui.components.MarkdownDocument
import io.github.kineks0_0.luminaweave.ui.components.StreamingDocument
import io.github.kineks0_0.luminaweave.ui.components.hasMarkdown
import io.github.kineks0_0.luminaweave.ui.components.plainPrefix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes

// 网页前后的正文共用一套下标。流式阶段的网页占一位，定稿使用真实源码范围。
internal data class MessagePart(
    val text: String, val start: Int = 0, val page: Int? = null,
    val markdown: Boolean = false, val document: MarkdownDocument? = null, val plainStart: Int = 0
)

// 表格、卡片等之后尚无格式的末段继续用普通正文绘制，保留行内光标。
private fun MessagePart.parsed(state: MarkdownState.Success): MessagePart {
    val last = state.node.children.lastOrNull()
    val plain = if (last?.type == MarkdownElementTypes.PARAGRAPH && !hasMarkdown(text.substring(last.startOffset)))
        last.startOffset else text.length
    return copy(document = MarkdownDocument(state, streaming = true), plainStart = plain)
}

internal fun messageParts(text: String, pages: List<IntRange>): List<MessagePart> {
    if (pages.isEmpty()) return listOf(MessagePart(text))
    var start = 0
    return (0..pages.size).map { index ->
        val page = pages.getOrNull(index)
        var end = page?.first ?: text.length
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        val part = text.substring(start, end)
        MessagePart(part, start, page?.first, hasMarkdown(part)).also { start = (page?.last ?: end) + 1 }
    }
}

private fun streamParts(text: String): List<MessagePart> {
    if (HtmlSlot !in text) return listOf(MessagePart(text, markdown = hasMarkdown(text)))
    return messageParts(text, buildList {
        for (index in text.indices) if (text[index] == HtmlSlot) add(index..index)
    })
}

internal class StreamParser {
    private var previous = emptyList<MessagePart>()
    private var tail: StreamingDocument? = null

    fun prepare(text: String, input: DisplayInput? = null, web: Boolean = false): Prepared {
        val offsets = input?.let { DisplayOffsets(text) }
        val source = if (input != null) input.stream(web, offsets) else text
        val parts = streamParts(source).mapIndexed { index, part ->
            val old = previous.getOrNull(index)
            if (old != null && old.text == part.text) {
                if (old.start == part.start && old.page == part.page) old
                else old.copy(start = part.start, page = part.page)
            } else if (!part.markdown) part
            else {
                // 只有最后一段仍能追加。已结束的网页前文直接复用上次的解析结果。
                val parser = tail?.takeIf { index == previous.lastIndex } ?: StreamingDocument()
                if (part.page == null) tail = parser
                parser.parse(part.text)?.let { part.parsed(it) } ?: part
            }
        }
        previous = parts
        return Prepared(source, parts = parts, offsets = offsets)
    }
}

// 普通短正文可以立即上屏。一次只解析一版完整输入，解析期间的多次追加合并为下一版。
@Composable
internal fun rememberStreamContent(
    text: String, input: DisplayInput? = null, web: Boolean = false,
    state: MutableState<Prepared?> = remember { mutableStateOf(null) }
): Prepared {
    val direct = remember(text, input, web) {
        if (web || input?.rules?.isNotEmpty() == true || text.length > MessageBlockSize) null
        else streamParts(text).takeUnless { parts -> parts.any { it.markdown } }?.let { Prepared(text, parts = it) }
    }
    var shown by state
    if (direct != null) {
        SideEffect { shown = direct }
        return direct
    }
    val latest by rememberUpdatedState(text to input)
    LaunchedEffect(web) {
        val parser = StreamParser()
        snapshotFlow { latest }.collect { (source, rules) ->
            shown = withContext(Dispatchers.Default) { MessageStats.measureText { parser.prepare(source, rules, web) } }
        }
    }
    // 首次解析前只播放已经确定的纯文字前缀。显示规则生效前不暴露原文。
    shown?.let { return it }
    val initial = remember {
        val prefix = if (web || input?.rules?.isNotEmpty() == true) ""
            else plainPrefix(text.substringBefore(HtmlSlot).take(MessageBlockSize))
        Prepared(prefix)
    }
    // 首帧提交时后台可能已返回完整结果。
    SideEffect { if (shown == null) shown = initial }
    return initial
}
