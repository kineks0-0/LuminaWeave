package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.util.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.ui.plugins.WebStatsButton
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.ui.plugins.WebBridge
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.pageSize
import io.github.kineks0_0.luminaweave.ui.components.blockTransition
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.plugins.WebPanel
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun webParagraph() = if (ChatStyles.reply.enabled && !ChatStyles.wrapReply) Modifier.replyBubble() else Modifier

@Composable
internal fun HtmlCodeLine() {
    Text("</> HTML", Modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(Radius.Xs))
        .padding(horizontal = Spacing.Md.size, vertical = Spacing.Sm.size),
        style = TypeScale.Caption, fontFamily = FontFamily.Monospace, color = Ink, maxLines = 1)
}

@Composable
internal fun TavernMessage(
    prepared: MessageDisplay.Prepared, message: ChatMessage, source: String,
    replyKey: PageKey?, modifier: Modifier, onReady: (() -> Unit)? = null, scrolling: () -> Boolean
) {
    val web = LocalTavernWeb.current
    SideEffect { web.hasPages = true }
    var opened by remember(prepared.pages) { mutableStateOf<TavernPage?>(null) }
    var raw by remember { mutableStateOf(false) }
    val style = LocalTextStyle.current.merge(LocalStyles.current.message(false))
    val paragraph = webParagraph()
    val pages = prepared.pages
    val parts = prepared.parts
    // 识别完成后，正文片段仍在异步排版。保留整条回复高度直到所有片段就绪。
    val cache = LocalRenderCache.current
    val pending = remember(parts, cache) {
        parts.indices.filter { it in prepared.markdownParts || cache != null && parts[it].length > MessageBlockSize }
            .toMutableStateList()
    }
    val body = if (replyKey == null) modifier else modifier.pageSize(replyKey, ready = pending.isEmpty())
    @Composable fun part(index: Int) {
        val text = parts[index]
        if (text.isEmpty()) return
        val block = Modifier.blockTransition(replyKey?.reply?.transitions, web.performance.animate && onReady == null).then(paragraph)
        val ready: (() -> Unit)? = if ((replyKey != null || onReady != null) && index in pending) ({
            if (pending.remove(index) && pending.isEmpty()) onReady?.invoke()
        }) else null
        if (index in prepared.markdownParts) CompositionLocalProvider(LocalMessageSegment provides index) {
            MarkdownBody(text, block, style, behindPreview = onReady != null, onReady = ready)
        } else if (text.length > MessageBlockSize && cache != null) {
            LongMessage(cache, text, block, style, onReady = ready)
        } else ParagraphText(text, block, style)
    }
    Column(body, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((index, page) in pages.withIndex()) {
            part(index)
            val inline = replyKey != null
            @Composable fun actions() {
                ChatHint(enabled = !ChatStyles.wrapReply) {
                    val actionColor = if (ChatStyles.wrapReply) LocalStyles.current.background(false).foreground() else Ink
                    FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                        if (inline) TextButton({ opened = page }) { Text("打开网页", color = actionColor) }
                        else OutlinedButton({ opened = page }) {
                            Glyph(AppIcons.Expand, size = 16, tint = actionColor)
                            Spacer(Modifier.width(6.dp))
                            Text(if (pages.size == 1) "查看页面" else "查看页面 ${index + 1}", color = actionColor)
                        }
                        WebStatsButton("$source · 第 ${index + 1} 页", fullScreen = false)
                        if (index == 0) TextButton({ raw = true }) { Text("查看原文", color = actionColor) }
                    }
                }
            }
            if (inline) {
                val id = replyKey.copy(index = index, pageCount = pages.size)
                InlinePage(id, prepared, message, "$source · 第 ${index + 1} 页", scrolling) { actions() }
            } else actions()
        }
        part(pages.size)
    }
    if (raw || opened != null) TavernPageDialog(opened, message, pages.indexOf(opened), "$source · 第 ${pages.indexOf(opened) + 1} 页") {
        opened = null
        raw = false
    }
}

@Composable
internal fun TavernPage.bridge(message: ChatMessage, index: Int = 0, filled: () -> Unit = {}): WebBridge? {
    if (WebDependency.Helper !in LocalTavernWeb.current.dependencies) return null
    val session = LocalTavernWeb.current.session ?: return null
    val script = helper ?: return null
    val data = session.snapshot ?: return null
    val scope = rememberCoroutineScope()
    val binding = remember(script, message.id) { "(data, post) => ($script)(data, ${message.id}, post)" }
    return WebBridge(binding, data, message = message, pageIndex = index) { action ->
        scope.launch {
            try {
                if (session.apply(message, action)) filled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write("酒馆助手", e.message ?: "网页操作失败", "ERROR")
            }
        }
    }
}

// 一条回复可能有多个网页。离屏后保留实际高度，避免回收 WebView 时滚动位置跳动。
@Composable
private fun InlinePage(
    id: PageKey, prepared: MessageDisplay.Prepared, message: ChatMessage, source: String, scrolling: () -> Boolean,
    actions: @Composable () -> Unit
) {
    val index = requireNotNull(id.index)
    val page = prepared.pages[index]
    var visible by remember { mutableStateOf(false) }
    var mounted by remember(id, page.html) { mutableStateOf(false) }
    val web = LocalTavernWeb.current
    val limits = requireNotNull(web.height)
    if (visible && web.performance.preload > 0) DisposableEffect(web, id, prepared) {
        val position = message.id to index
        web.visiblePages[position] = prepared
        onDispose { web.visiblePages.remove(position) }
    }
    var folded by remember(id) {
        mutableStateOf(id.reply.fromStream && !id.reply.measured(index) && web.preview.canPreload)
    }
    val animate = web.performance.animate && visible
    val viewport = Modifier.fillMaxWidth().onGloballyPositioned {
        val inWindow = !it.boundsInWindow().isEmpty
        // 流式交接的高度过渡会短暂裁掉已开始加载的网页。首帧前仅在滚动时回收。
        if (!inWindow && visible && folded && !scrolling()) return@onGloballyPositioned
        visible = inWindow
        if (!visible && mounted) {
            // 已保留的末条网页在半屏内仅暂停，避免短距离折返重建绘制层。
            val height = it.findRootCoordinates().size.height
            val top = it.positionInRoot().y
            mounted = top < height * 1.5f && top + it.size.height > -height * .5f && web.performance.running == 0 &&
                id.keepLatest(web.session?.chat?.messages?.lastOrNull()?.id, web.keepLatestLimit)
        }
    }
    Column(viewport) {
        PageSlot(id, folded, animate, Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().heightIn(limits.first.dp, limits.last.dp), propagateMinConstraints = true) {
                if ((visible || mounted) && web.session?.loading != true) {
                    WebPanel(page.html, !page.isolated, source, click = null, pageKey = id, bridge = page.bridge(message),
                        tavern = web, scrolling = !mounted && scrolling(), paused = !visible,
                        onReady = { folded = false; mounted = true }) {
                        SideEffect { folded = false }
                        ChatHint(enabled = !ChatStyles.wrapReply) { Text("网页加载失败", style = NoteTextStyle) }
                    }
                } else Spacer(Modifier.fillMaxWidth().pageSize(id, ready = false))
            }
        }
        // 操作栏跟随可见底边移动，收起时也不会提前跳到网页的最终高度。
        Column(Modifier.blockTransition(id.reply.transitions, animate)) {
            if (!folded) {
                Spacer(Modifier.height(6.dp))
                actions()
            }
        }
    }
}

// 折叠行决定列表占位，网页在同一位置按自己的高度加载。就绪后只展开外层视口。
@Composable
internal fun PageSlot(
    id: PageKey, folded: Boolean, animate: Boolean, modifier: Modifier, content: @Composable () -> Unit
) {
    Box(modifier.blockTransition(id.reply.transitions, animate)) {
        val layer = if (folded) Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
            .alpha(0f).clearAndSetSemantics { } else Modifier.fillMaxWidth()
        Box(layer) { content() }
        if (folded) HtmlCodeLine()
    }
}

// 分块排版期间由流式末帧占位，正式正文按实际高度测量，就绪后再过渡整条回复。
@Composable
internal fun BoxScope.replyTransition(initial: Int, preparing: Boolean): Modifier {
    if (preparing) return Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
        .drawWithContent { }.clearAndSetSemantics { }
    val duration = TransitionMillis * LocalMotionScale.current
    if (initial == 0 || duration <= 0) return Modifier
    var finished by remember { mutableStateOf(false) }
    if (finished) return Modifier
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(duration, easing = MotionEasing))
        finished = true
    }
    return Modifier.clipToBounds().layout { measurable, constraints ->
        val reply = measurable.measure(constraints)
        val height = lerp(initial, reply.height, progress.value)
        layout(reply.width, constraints.constrainHeight(height)) { reply.place(0, 0) }
    }
}

@Composable
private fun TavernPageDialog(page: TavernPage?, message: ChatMessage, index: Int, pageSource: String, close: () -> Unit) {
    var scripts by remember(page) { mutableStateOf(true) }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = PageSurface) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Glyph(AppIcons.Close, "关闭页面") }
                    Text(if (page == null) "消息原文" else "原卡页面", Modifier.weight(1f), style = RowTextStyle)
                    if (page != null) WebStatsButton(pageSource, fullScreen = true)
                    if (page != null && !page.isolated) TextButton({ scripts = !scripts }) {
                        Text(if (scripts) "停用脚本" else "允许脚本")
                    }
                }
                HorizontalDivider()
                val source: @Composable () -> Unit = {
                    SelectionContainer(Modifier.verticalScroll(rememberScrollState()).padding(PageInset)) {
                        Text(message.text, style = ReplyMessageStyle)
                    }
                }
                if (page == null) source()
                else if (scripts && LocalTavernWeb.current.session?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth())
                else WebPanel(page.html, scripts && !page.isolated, pageSource, click = null,
                    bridge = if (scripts) page.bridge(message, index, close) else null,
                    tavern = LocalTavernWeb.current, fallback = source)
            }
        }
    }
}
