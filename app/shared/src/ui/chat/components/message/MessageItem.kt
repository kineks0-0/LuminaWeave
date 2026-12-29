package io.github.kineks0_0.luminaweave.ui.chat.components.message

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.foundation.text.selection.SelectionContainer
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.request.ImageTags
import io.github.kineks0_0.luminaweave.ui.art.ArtSheet
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.needsStoryForDisplay
import io.github.kineks0_0.luminaweave.ui.art.ArtEditor
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.PopupMenu
import io.github.kineks0_0.luminaweave.ui.plugins.web.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.web.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.web.pageSize
import io.github.kineks0_0.luminaweave.platform.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.render.*
import io.github.kineks0_0.luminaweave.ui.render.animation.behindPreview
import io.github.kineks0_0.luminaweave.ui.render.animation.rememberReplyTransition
import io.github.kineks0_0.luminaweave.ui.render.animation.userBubble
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
    replyContent: (@Composable () -> Unit)?, display: MessageDisplay, liveReply: ReplyPlayback, replay: ReplyReplay? = null,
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
    var more by remember { mutableStateOf(false) }
    var deleting by remember(chat.active, message.id, message.contentRevision) { mutableStateOf(false) }
    if (deleting && state != null) DeleteMessageDialog(state, chat, message) { deleting = false }
    var press by remember { mutableStateOf<IntOffset?>(null) }
    var shortHeight by remember(replyContent != null) { mutableStateOf<Int?>(null) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val actions = Modifier.align(alignment)
        .pointerInput(message.id) {
            detectTapGestures(onLongPress = {
                more = false
                press = it.round()
                menu = true
            })
        }
        .semantics { onLongClick("消息操作") { press = null; more = false; menu = true; true } }
    val source = "酒馆 · 会话 ${chat.id} · 消息 ${message.id}"
    val active = if (streaming) replay?.playback ?: liveReply else null
    var lastPlayback by remember(display, message.id, message.contentRevision) {
        mutableStateOf(active ?: ReplyPlayback())
    }
    val playback = active ?: lastPlayback
    if (playback !== lastPlayback) SideEffect { lastPlayback = playback }
    val content = if (replyContent != null) null else {
        val entry = remember(display, message, depth, streaming) { display.entry(message, depth, streaming) }
        entry.contentState(hideTags, supportsWebPanels, source, replay, playback)
    }
    val prepared = content?.prepared
    val pages = prepared?.pages
    // 将 WebView 录入整条回复的离屏模糊层会导致 Android 渲染线程崩溃。
    val transition = if (message.fromUser || replyContent != null || !pages.isNullOrEmpty()) null else
        key(display, message.contentRevision) { rememberReplyTransition(message.id) }
    Box(actions.then(transition?.modifier() ?: Modifier)) {
        val messageStyle = LocalStyles.current.message(message.fromUser)
        if (content == null) replyContent?.invoke() else {
            val preview = content.preview
            if (content.pending) {
                display.Pending(message.id)
            } else if (message.fromUser && depth == 0 && message.id in display.pending) {
                // 提问气泡替换异步占位时，等待区仍贴住底边。
                SideEffect(LocalHeightFrame.current)
            }
            if (preview != null) key(playback) {
                StreamingReplyText(
                    content = preview, playback = playback,
                    messageId = message.id,
                    transition = transition, viewport = viewport,
                    modifier = if (preview.parts.size > 1) Modifier.webReply(viewport).fillMaxWidth() else bubble,
                    onTextLayout = { shortHeight = if (it.lineCount <= 3) it.size.height else null }
                )
            }
            val animate = pages.isNullOrEmpty() || LocalTavernWeb.current.performance.animate
            SideEffect {
                viewport?.animate = animate
                viewport?.ready = content.ready
                if (preview == null && prepared != null && content.onReady == null) playback.finish(prepared, transition.takeIf { animate })
            }
            if (preview != null && prepared?.retainPreview != true) return@Box
            val retain = preview != null
            val onReady = content.onReady
            val frontend = content.frontend
            val text = content.layoutText
            val style = LocalTextStyle.current.merge(messageStyle)
            val height = if (content.trackHeight) {
                rememberMessageHeight(display.cache, chat.id, message, text, style)
            } else null
            if (pages == null || pages.isNotEmpty()) {
                val web = LocalTavernWeb.current
                val id = if (web.height != null && web.session != null && frontend != null) {
                    val density = LocalDensity.current
                    val layout = TavernPageSizes.Layout(frontend, web.height, density.density, density.fontScale, web.dependencies, web.restrictNetwork, web.session.active(), ChatStyles.webLayout(), prepared?.panelProfile)
                    PageKey(web.session.pageSizes.reply(chat.id, web.session.branch.id, message, text, layout,
                        recognized = pages != null, fromStream = content.fromStream,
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
                    TavernMessage(requireNotNull(prepared), message, source, id, body, onReady, transition, visibleViewport) {
                        scroll.isScrollInProgress
                    }
                }
            } else if (prepared.markdown) {
                val limit = with(LocalDensity.current) { style.lineHeight.toPx() * 3 }
                val body = if (retain) behindPreview().replyBubble() else bubble
                MarkdownBody(text, body.onSizeChanged { size ->
                    shortHeight = size.height.takeIf { it <= limit }
                }, style, display.cache, height, behindPreview = retain, paceLayout = content.paceLayout && !scroll.isScrollInProgress,
                    document = prepared.parts.first().document, onReady = onReady)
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
                    val region = transition?.region(0)
                    Text(
                        text, body.then(region?.modifier ?: Modifier),
                        style = style,
                        onTextLayout = if (!menu && region == null) null else { layout ->
                            region?.layout = layout
                            if (menu) shortHeight = layout.size.height.takeIf { layout.lineCount <= 3 }
                        }
                    )
                }
            }
        }
        PopupMenu(menu, { menu = false }, press = press) {
            val hasTags = if (menu && hideTags) produceState(false, message) {
                value = withContext(Dispatchers.Default) { ImageTags.containsMatchIn(message.text) }
            }.value else false
            val summary = state != null && !streaming
            val secondary = listOf(hasTags, canDraw, summary).count { it }
            val tail = state != null && !streaming && chat.canReplaceReply(message)
            if (more) {
                PageItem("更多操作", back = true) { more = false }
                Divider()
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ActionItem("复制", AppIcons.Copy, modifier = Modifier.weight(1f)) {
                        scope.launch { clipboard.setText(AnnotatedString(display.entry(message, depth).text())) }
                    }
                    VerticalDivider(Modifier.height(Spacing.Xl.size), color = Ink.copy(alpha = .1f))
                    ActionItem("编辑", AppIcons.Edit, enabled = !chat.busy, modifier = Modifier.weight(1f)) {
                        edit(message, shortHeight)
                    }
                }
                Divider()
                if (message.fromUser) ActionItem("编辑后重发", AppIcons.Rewind, enabled = !chat.savingMessage) {
                    editInComposer(message)
                }
                val canGenerate = chat.storyReady && !chat.busy
                if (tail) ActionItem("重新生成", AppIcons.Retry, enabled = canGenerate) {
                    state.replaceReply(message)
                }
                if (message.fromUser && chat.active.messages.lastOrNull()?.id == message.id) {
                    ActionItem("重新生成", AppIcons.Retry, enabled = canGenerate) { regenerate(message) }
                } else {
                    ActionItem("在新分支生成", AppIcons.Branch, enabled = canGenerate) { regenerate(message) }
                }
                Divider()
                ActionItem("回到这里", AppIcons.Rewind) { chat.select(chat.active, message.id) }
                ActionItem("查看分支", AppIcons.List, click = branches)
                if (secondary > 1) PageItem("更多操作") { more = true }
            }
            if (more || secondary == 1) {
                if (hasTags) ActionItem("查看原文", AppIcons.Document) { original = true }
                if (canDraw) ActionItem("生成插图", AppIcons.Camera) { draw = true }
                if (summary) ActionItem("查看关联摘要", AppIcons.ListChecks) { state.showMemory(message.id) }
            }
            if (!more && state != null && !streaming) {
                Divider()
                ActionItem("删除", AppIcons.Delete, enabled = !chat.busy, destructive = true) { deleting = true }
            }
        }
    }
}

@Composable
private fun DeleteMessageDialog(state: AppState, chat: Conversation, message: ChatMessage, close: () -> Unit) {
    val path = chat.active.messages
    val index = path.indexOfFirst { it.id == message.id }
    if (index < 0) return
    val after = path.lastIndex - index
    var following by remember(after) { mutableStateOf(false) }
    val end = if (following) path.lastIndex else index
    val hasArt = (index..end).any { state.art.list(chat.id, path[it].id).isNotEmpty() }
    PanelDialog(
        onDismissRequest = close,
        title = { Text("删除消息？") },
        text = {
            Column {
                if (after > 0) {
                    Column(Modifier.selectableGroup()) {
                        for (all in listOf(false, true)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = TouchTarget)
                                .selectable(following == all, role = Role.RadioButton) { following = all },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                                RadioButton(following == all, null)
                                Text(if (all) "删除此条及之后的 $after 条消息" else "仅删除此条")
                            }
                        }
                    }
                    Spacer(Modifier.height(Spacing.Sm.size))
                }
                if (hasArt) Text("关联插图将一并删除。")
                Text("仅影响当前分支，无法撤销。")
            }
        },
        dismissButton = { TextButton(close) { Text("取消") } },
        confirmButton = {
            TextButton({
                close()
                state.confirmDeleteMessage(message, following)
            }, enabled = !chat.busy) { Text("删除", color = MaterialTheme.colorScheme.error) }
        }
    )
}
