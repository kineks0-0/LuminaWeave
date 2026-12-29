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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.foundation.text.selection.SelectionContainer
import io.github.kineks0_0.luminaweave.app.plugins.ImageTags
import io.github.kineks0_0.luminaweave.ui.art.ArtSheet
import io.github.kineks0_0.luminaweave.app.plugins.TavernPageSizes
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.needsStoryForDisplay
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.ui.art.ArtEditor
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.LocalHeightFrame
import io.github.kineks0_0.luminaweave.ui.components.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.renderState
import io.github.kineks0_0.luminaweave.ui.components.MessageHeight
import io.github.kineks0_0.luminaweave.ui.components.messageHeight
import io.github.kineks0_0.luminaweave.ui.components.rememberMessageHeight
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.MessageViewport
import io.github.kineks0_0.luminaweave.ui.components.PopupMenu
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.pageSize
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    onPositioned: ((LayoutCoordinates) -> Unit)? = null,
    cache: RenderCache? = LocalRenderCache.current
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
        val progress = if (seconds == null) remember(started) { mutableIntStateOf(0) } else null
        if (!expanded && progress != null) SideEffect { progress.intValue = text.length }
        if (expanded) {
            Box(Modifier.padding(bottom = RowPadding)) {
                ChatHint(block = true) {
                    if (progress != null) {
                        StreamingReplyText(text, messageId = 0, progress = progress, reasoning = true)
                    } else if (text.length > MessageBlockSize) {
                        val layouts = cache ?: remember { RenderCache() }
                        LongMessage(layouts, text, Modifier, SummaryTextStyle.copy(color = Muted))
                    } else Text(text, style = SummaryTextStyle, color = Muted)
                }
            }
        }
    }
}

@Composable
private fun MessageDisplay.Pending(id: Int) {
    DisposableEffect(this, id) {
        pending.add(id)
        onDispose { pending.remove(id) }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun ColumnScope.MessageItem(
    chat: Conversation, message: ChatMessage, depth: Int, streaming: Boolean, scroll: LazyListState,
    edit: (ChatMessage, Int?) -> Unit, regenerate: (ChatMessage) -> Unit,
    editInComposer: (ChatMessage) -> Unit, branches: () -> Unit,
    replyContent: (@Composable () -> Unit)?, display: MessageDisplay, progress: MutableIntState, replay: ReplyReplay? = null,
    viewport: MessageViewport? = null
) {
    val alignment = if (message.fromUser) Alignment.End else Alignment.Start
    val bubble = if (message.fromUser) Modifier.userBubble(message.id) else Modifier.replyBubble(viewport)
    val waiting = !chat.storyReady && (replyContent != null || message.needsStoryForDisplay())
    if (waiting || !streaming && display.waitingForMirror(message)) {
        display.Pending(message.id)
        val size = remember(display, message) { MessageHeight(display.cache, chat.id, message, null) }
        Spacer(Modifier.align(alignment).then(bubble).messageHeight(size, ready = false).height(32.dp))
        return
    }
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
    val scope = rememberCoroutineScope()
    val actions = Modifier.align(alignment)
        .pointerInput(message.id) {
            detectTapGestures(onLongPress = {
                press = it.round()
                menu = true
            })
        }
        .semantics { onLongClick("消息操作") { press = null; menu = true; true } }
    Box(actions) {
        val messageStyle = LocalStyles.current.message(message.fromUser)
        if (replyContent != null) replyContent() else {
            val entry = remember(display, message, depth, streaming) { display.entry(message, depth, streaming) }
            val request = entry.request(hideTags, supportsWebPanels)
            val frontend = request.frontend
            val source = "酒馆 · 会话 ${chat.id} · 消息 ${message.id}"
            var preview by remember(message.id, message.contentRevision) { mutableStateOf<String?>(null) }
            // 同一条消息再次经过渲染节点时，保留上一版内容，直到新块准备好。
            var previous by remember(entry, frontend, request.pipeline) { mutableStateOf<MessageDisplay.Prepared?>(null) }
            val result = if (streaming) null else renderState(entry, request, { entry.ready(request) }) {
                entry.present(request, source, previous != null, preview != null)
            }.value
            // 普通正文直接参与本帧测量，只有网页预览和正则替换才需要异步处理。
            val input = if (replay == null) request.input else request.input.copy(text = replay.text)
            val direct = if (streaming && !entry.preview && input.rules.isEmpty()) input.text else null
            if (direct != null) {
                SideEffect { preview = direct }
            } else if (streaming) {
                val webPreview = entry.preview
                val current by rememberUpdatedState(input)
                LaunchedEffect(message.id, webPreview) {
                    snapshotFlow { current }.collect { preview = entry.text(it, webPreview) }
                }
            } else if (result == null) {
                display.Pending(message.id)
            } else if (message.fromUser && depth == 0 && message.id in display.pending) {
                // 提问气泡替换异步占位时，等待区仍贴住底边。
                SideEffect(LocalHeightFrame.current)
            }
            val prepared = result ?: previous
            if (!streaming && prepared != null) SideEffect { previous = prepared }
            val text = direct ?: prepared?.text ?: preview ?: request.replacement ?: request.input.text
            val pages = prepared?.pages
            val markdown = prepared?.markdown == true
            // 网页和正文就绪前保留最后一帧，避免把展开的 HTML 送入文本排版。
            val retain = !streaming && preview != null && when {
                pages == null -> true
                pages.isEmpty() -> markdown || text.length > MessageBlockSize
                else -> prepared.markdownParts.any { prepared.parts[it].length > MessageBlockSize }
            }
            if (streaming || retain) {
                val visible = direct ?: preview.orEmpty()
                StreamingReplyText(
                    text = visible,
                    messageId = message.id,
                    progress = remember(message.id) { replay?.progress ?: progress },
                    viewport = viewport,
                    modifier = if (HtmlSlot in visible) Modifier.webReply(viewport).fillMaxWidth() else bubble,
                    onTextLayout = { shortHeight = if (it.lineCount <= 3) it.size.height else null }
                )
            }
            val animate = pages.isNullOrEmpty() || LocalTavernWeb.current.performance.animate
            var measuring by remember(prepared) {
                mutableStateOf(pages?.isEmpty() == true && (markdown || text.length > MessageBlockSize))
            }
            SideEffect {
                viewport?.animate = animate
                viewport?.ready = streaming || retain || prepared != null && !measuring
            }
            if (streaming || retain && pages == null) return@Box
            if (preview != null && !retain) SideEffect { preview = null }
            val onReady: (() -> Unit)? = if (retain || measuring) ({
                measuring = false
                if (retain) preview = null
            }) else null
            val style = LocalTextStyle.current.merge(messageStyle)
            val trackHeight = pages == null || pages.isEmpty() &&
                (markdown || text.length > MessageBlockSize || frontend != null && '<' in text)
            val height = if (trackHeight) {
                rememberMessageHeight(display.cache, chat.id, message, text, style)
            } else null
            if (pages == null || pages.isNotEmpty()) {
                val web = LocalTavernWeb.current
                val id = if (web.height != null && web.session != null && frontend != null) {
                    val density = LocalDensity.current
                    val layout = TavernPageSizes.Layout(frontend, web.height, density.density, density.fontScale, web.dependencies, web.restrictNetwork, web.session.active(), ChatStyles.webLayout(), prepared?.panelProfile)
                    PageKey(web.session.pageSizes.reply(chat.id, web.session.branch.id, message, text, layout,
                        recognized = pages != null, fromStream = preview != null,
                        signature = pages?.firstOrNull()?.sourceSignature), preview = web.preview.enabled)
                } else null
                val visibleViewport = viewport.takeUnless { retain || message.fromUser }
                val webBody = Modifier.webReply(visibleViewport)
                val modifier = if (id == null) webBody else webBody.fillMaxWidth()
                if (pages == null) {
                    val placeholder = when {
                        height?.available == true -> bubble.messageHeight(height, ready = false)
                        id != null -> modifier.pageSize(id, ready = false)
                        else -> modifier
                    }
                    Spacer(placeholder.height(32.dp))
                } else key(message.id, message.contentRevision) {
                    val body = if (retain) behindPreview().then(modifier) else modifier
                    TavernMessage(requireNotNull(prepared), message, source, id, body, onReady, visibleViewport) {
                        scroll.isScrollInProgress
                    }
                }
            } else if (markdown) {
                val limit = with(LocalDensity.current) { style.lineHeight.toPx() * 3 }
                val body = if (retain) behindPreview().replyBubble() else bubble
                MarkdownBody(text, body.onSizeChanged { size ->
                    shortHeight = size.height.takeIf { it <= limit }
                }, style, display.cache, height, behindPreview = retain, onReady = onReady)
            } else if (text.length > MessageBlockSize) {
                // 首次排版直接使用实测高度，避免从占位高度逐帧展开整篇正文。
                val body = if (retain) behindPreview().replyBubble() else bubble
                LongMessage(display.cache, text, body, messageStyle, height, onReady)
            } else {
                val body = bubble.messageHeight(height, ready = true)
                if (LocalParagraphGap.current > 0 && "\n\n" in text) {
                    val limit = with(LocalDensity.current) { messageStyle.lineHeight.toPx() * 3 }
                    ParagraphText(text, body.onSizeChanged { size -> shortHeight = size.height.takeIf { it <= limit } }, messageStyle)
                } else {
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
                scope.launch { clipboard.setText(AnnotatedString(display.entry(message, depth).text())) }
            }
            ActionItem("编辑", AppIcons.Edit, enabled = !chat.busy) { edit(message, shortHeight) }
            if (menu && hideTags) {
                val hasTags by produceState(false, message) {
                    value = withContext(Dispatchers.Default) { ImageTags.containsMatchIn(message.text) }
                }
                if (hasTags) ActionItem("查看原文", AppIcons.Document) { original = true }
            }
            if (canDraw) ActionItem("生成插图", AppIcons.Camera) { draw = true }
            ActionItem("重新生成", AppIcons.Retry, enabled = chat.storyReady && !chat.busy) { regenerate(message) }
            ActionItem("回到这里", AppIcons.Rewind) { chat.select(chat.active, message.id) }
            if (message.fromUser) {
                ActionItem("回到这里编辑输入", AppIcons.Rewind) { editInComposer(message) }
            }
            if (state != null && !streaming) ActionItem("查看关联摘要", AppIcons.ListChecks) { state.showMemory(message.id) }
            ActionItem("查看分支", AppIcons.Branch, click = branches)
        }
    }
}
