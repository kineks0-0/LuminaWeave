package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.foundation.text.selection.SelectionContainer
import io.github.kineks0_0.luminaweave.app.plugins.ImageTags
import io.github.kineks0_0.luminaweave.ui.art.ArtSheet
import io.github.kineks0_0.luminaweave.app.plugins.TavernPageSizes
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.art.ArtEditor
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.messageHeight
import io.github.kineks0_0.luminaweave.ui.components.rememberMessageHeight
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.PopupMenu
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.pageSize
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.time.TimeMark

@Composable
internal fun ReasoningHeader(
    label: String,
    expanded: Boolean,
    streaming: Boolean,
    started: TimeMark? = null,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    floating: Boolean = false
) {
    Row(
        modifier
            .clickable(onClick = onToggle)
            .heightIn(min = if (floating) 40.dp else TouchTarget)
            .padding(horizontal = if (floating) 14.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ReasoningLabel(label, expanded, streaming, started)
    }
}

@Composable
internal fun ReasoningLabel(label: String, expanded: Boolean, streaming: Boolean, started: TimeMark? = null) {
    HintRow {
        ThinkingTitle(label, streaming)
        Spacer(Modifier.width(Spacing.Xs.size))
        DisclosureArrow(expanded)
        if (started != null) {
            val elapsed by produceState(0L, started) {
                while (true) {
                    value = started.elapsedNow().inWholeSeconds
                    delay(1000)
                }
            }
            Text("$elapsed 秒", Modifier.padding(start = IconGap), style = NoteTextStyle, color = Muted)
        }
    }
}

@Composable
internal fun ReasoningSection(
    text: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    seconds: Long? = null,
    started: TimeMark? = null,
    headerPinned: Boolean = false,
    onPositioned: ((LayoutCoordinates) -> Unit)? = null
) {
    val label = when (seconds) {
        null -> "正在思考…"
        0L -> "已思考不到 1 秒"
        else -> "已思考 $seconds 秒"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .let { if (onPositioned != null) it.onGloballyPositioned(onPositioned) else it }
    ) {
        if (headerPinned) Spacer(Modifier.height(TouchTarget))
        else ReasoningHeader(label, expanded, streaming = seconds == null, started = started, onToggle = onToggle)
        Expandable(expanded) {
            val body = if (seconds == null) Modifier.streamingHeight() else Modifier
            Box(body.padding(bottom = RowPadding)) {
                ChatHint(block = true) { Text(text, style = SummaryTextStyle, color = Muted) }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun ColumnScope.MessageItem(
    chat: Conversation, message: ChatMessage, depth: Int, streaming: Boolean, scroll: LazyListState,
    edit: (ChatMessage, Int?) -> Unit, regenerate: (ChatMessage) -> Unit,
    editInComposer: (ChatMessage) -> Unit, branches: () -> Unit,
    replyContent: (@Composable () -> Unit)?, display: MessageDisplay, measurer: TextMeasurer, progress: MutableIntState
) {
    val state = LocalArtState.current
    val canDraw = !streaming && !message.fromUser && !message.interrupted && state?.imageTasks?.enabled() == true
    val hideTags = canDraw && state.imageTasks.automatic(chat) && state.art.groups.any { it.enabled && it.tag }
    var original by remember { mutableStateOf(false) }
    if (original) ArtSheet("回复原文", { original = false }) {
        SelectionContainer { Text(message.text) }
    }
    var draw by remember(chat, message.id, message.contentRevision) { mutableStateOf(false) }
    if (draw && state != null) ArtEditor(state, chat.role, "生成插图",
        state.art.refs(chat.role.id).selected(chat.role), message, close = { draw = false })
    var menu by remember { mutableStateOf(false) }
    var press by remember { mutableStateOf<IntOffset?>(null) }
    var shortHeight by remember(replyContent != null) { mutableStateOf<Int?>(null) }
    val clipboard = LocalClipboardManager.current
    val actions = Modifier.align(if (message.fromUser) Alignment.End else Alignment.Start)
        .pointerInput(message.id) {
            detectTapGestures(onLongPress = {
                press = it.round()
                menu = true
            })
        }
        .semantics { onLongClick("消息操作") { press = null; menu = true; true } }
    Box(actions) {
        val messageStyle = LocalStyles.current.message(message.fromUser)
        val bubble = if (message.fromUser) {
            Modifier.userBubble(message.id)
        } else Modifier.replyBubble()
        if (replyContent != null) replyContent() else {
            val entry = display.entry(message, depth, streaming)
            val raw = entry.visibleText
            val input = if (hideTags && '<' in raw) {
                remember(raw) { ImageTags.replace(raw, "").trimEnd() }
            } else raw
            val frontend = if (supportsWebPanels && !message.fromUser && !streaming && !message.interrupted)
                chat.tavernFrontend else null
            val source = "酒馆 · 会话 ${chat.id} · 消息 ${message.id}"
            val custom = !streaming && !message.interrupted && chat.renderers.isNotEmpty()
            val pipeline = if (custom) display.pipeline.value else null
            var prepared by remember(entry, input, frontend, pipeline) {
                val initial = when {
                    custom -> null
                    frontend == null || '<' !in input -> MessageDisplay.Prepared(input, emptyList())
                    else -> entry.cached(frontend, input)?.let { MessageDisplay.Prepared(input, it) }
                }
                mutableStateOf(initial)
            }
            if (prepared == null) {
                DisposableEffect(display, message.id) {
                    display.pending.add(message.id)
                    onDispose { display.pending.remove(message.id) }
                }
            }
            if (custom || prepared == null) LaunchedEffect(entry, input, frontend, pipeline) {
                prepared = entry.prepare(input, frontend, source)
            }
            val text = prepared?.text ?: input
            val pages = prepared?.pages
            val markdown = !streaming && pages != null && pages.isEmpty() &&
                remember(display.cache, text) { display.cache.isMarkdown(text) }
            // 最终正文就绪前保留同一条流式回复，避免长消息瞬间收缩到占位高度。
            var finishing by remember(message.id, message.contentRevision) { mutableStateOf(streaming) }
            val retain = !streaming && finishing && (pages == null || markdown)
            if (streaming || retain) {
                StreamingReplyText(
                    text = text,
                    messageId = message.id,
                    progress = remember(message.id) { progress },
                    modifier = bubble,
                    onTextLayout = { shortHeight = if (it.lineCount <= 3) it.size.height else null }
                )
            }
            if (streaming) return@Box
            if (finishing && !retain) SideEffect { finishing = false }
            val style = LocalTextStyle.current.merge(messageStyle)
            val height = if (markdown || frontend != null && '<' in text && pages.isNullOrEmpty()) {
                rememberMessageHeight(display.cache, chat.id, message, text, style)
            } else null
            if (pages == null || pages.isNotEmpty()) {
                val web = LocalTavernWeb.current
                val id = if (web.height != null && web.session != null && frontend != null) {
                    val density = LocalDensity.current
                    val layout = TavernPageSizes.Layout(frontend, web.height, density.density, density.fontScale, web.dependencies, web.restrictNetwork, web.session.active(), ChatStyles.webLayout(), web.session.panelProfile)
                    PageKey(web.session.pageSizes.reply(chat.id, web.session.branch.id, message, text, layout,
                        recognized = pages != null), preview = web.preview.enabled)
                } else null
                val modifier = if (id == null) Modifier.webReply() else Modifier.webReply().fillMaxWidth()
                if (pages == null) {
                    val placeholder = when {
                        height?.available == true -> bubble.messageHeight(height, ready = false)
                        id != null -> modifier.pageSize(id, ready = false)
                        else -> modifier
                    }
                    Spacer(placeholder.height(32.dp))
                } else key(message.id, message.contentRevision, text) {
                    TavernMessage(text, message, pages, source, id, modifier, scrolling = id != null && scroll.isScrollInProgress)
                }
            } else if (markdown) {
                val limit = with(LocalDensity.current) { style.lineHeight.toPx() * 3 }
                val body = if (retain) Modifier.drawWithContent { }.clearAndSetSemantics { }.then(bubble) else bubble
                MarkdownBody(text, body.onSizeChanged { size ->
                    shortHeight = size.height.takeIf { it <= limit }
                }, style, display.cache, height, onReady = if (retain) ({ finishing = false }) else null)
            } else {
                // 网页识别也可能返回纯文本，下次识别期间沿用本次尺寸。
                val body = bubble.messageHeight(height, ready = true)
                if (text.length > MessageBlockSize) {
                    LongMessage(display.cache, text, body, measurer, messageStyle)
                } else if (LocalParagraphGap.current > 0 && "\n\n" in text) {
                    val limit = with(LocalDensity.current) { messageStyle.lineHeight.toPx() * 3 }
                    ParagraphText(text, body.onSizeChanged { size -> shortHeight = size.height.takeIf { it <= limit } }, messageStyle)
                } else {
                    // 只有打开菜单时才需要行数来决定能否就地编辑。
                    Text(
                        text, body,
                        style = style,
                        onTextLayout = if (!menu) null else { layout ->
                            shortHeight = layout.size.height.takeIf { layout.lineCount <= 3 }
                        }
                    )
                }
            }
        }
        PopupMenu(menu, { menu = false }, press = press) {
            ActionItem("复制", AppIcons.Copy) {
                clipboard.setText(AnnotatedString(display.entry(message, depth, streaming).text.value))
            }
            ActionItem("编辑", AppIcons.Edit, enabled = !chat.busy) { edit(message, shortHeight) }
            if (menu && hideTags && ImageTags.containsMatchIn(message.text)) {
                ActionItem("查看原文", AppIcons.Document) { original = true }
            }
            if (canDraw) ActionItem("生成插图", AppIcons.Camera) { draw = true }
            ActionItem("重新生成", AppIcons.Retry, enabled = !chat.busy) { regenerate(message) }
            ActionItem("回到这里", AppIcons.Rewind) { chat.select(chat.active, message.id) }
            if (message.fromUser) {
                ActionItem("回到这里编辑输入", AppIcons.Rewind) { editInComposer(message) }
            }
            if (state != null && !streaming) ActionItem("查看关联摘要", AppIcons.ListChecks) { state.showMemory(message.id) }
            ActionItem("查看分支", AppIcons.Branch, click = branches)
        }
    }
}
