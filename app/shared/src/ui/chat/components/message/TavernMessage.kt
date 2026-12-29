package io.github.kineks0_0.luminaweave.ui.chat.components.message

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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebStatsButton
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebBridge
import io.github.kineks0_0.luminaweave.ui.plugins.web.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.web.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.web.pageSize
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebPanel
import io.github.kineks0_0.luminaweave.ui.render.*
import io.github.kineks0_0.luminaweave.ui.render.animation.ReplyTransition
import io.github.kineks0_0.luminaweave.ui.render.animation.behindPreview
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun webParagraph(viewport: MessageViewport?): Modifier {
    if (!ChatStyles.reply.enabled || ChatStyles.wrapReply) return Modifier
    // 独立气泡沿用普通正文的宽度和起点，网页留白只作用于网页。
    return Modifier.layout { measurable, constraints ->
        val inset = WebReplyInset.roundToPx()
        val child = measurable.measure(constraints.offset(horizontal = 2 * inset))
        layout(constraints.constrainWidth(child.width), child.height) { child.placeRelative(-inset, 0) }
    }.replyBubble(viewport)
}

@Composable
internal fun HtmlCodeLine(modifier: Modifier = Modifier) {
    Text("</> HTML", modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(Radius.Xs))
        .padding(horizontal = Spacing.Md.size, vertical = Spacing.Sm.size),
        style = TypeScale.Caption, fontFamily = FontFamily.Monospace, color = Ink, maxLines = 1)
}

@Composable
internal fun TavernMessage(
    prepared: MessageDisplay.Prepared, message: ChatMessage, source: String,
    replyKey: PageKey?, modifier: Modifier, onReady: (() -> Unit)? = null, transition: ReplyTransition? = null,
    viewport: MessageViewport? = null, scrolling: () -> Boolean
) {
    val web = LocalTavernWeb.current
    SideEffect { web.hasPages = true }
    var opened by remember(prepared.pages) { mutableStateOf<TavernPage?>(null) }
    var raw by remember { mutableStateOf(false) }
    val style = LocalTextStyle.current.merge(LocalStyles.current.message(false))
    val paragraph = webParagraph(viewport)
    val pages = prepared.pages
    val parts = prepared.parts
    // 识别完成后，正文片段仍在异步排版。保留整条回复高度直到所有片段就绪。
    val cache = LocalRenderCache.current
    val pending = remember(parts, cache) {
        parts.indices.filter { parts[it].markdown || cache != null && parts[it].text.length > MessageBlockSize }
            .toMutableStateList()
    }
    val body = if (replyKey == null) modifier else modifier.pageSize(replyKey, ready = pending.isEmpty())
    @Composable fun part(index: Int) {
        val text = parts[index].text
        if (text.isEmpty()) return
        val ready: (() -> Unit)? = if ((replyKey != null || onReady != null) && index in pending) ({
            if (pending.remove(index) && pending.isEmpty()) onReady?.invoke()
        }) else null
        if (parts[index].markdown) CompositionLocalProvider(LocalMessageSegment provides index) {
            MarkdownBody(text, paragraph, style, behindPreview = onReady != null, document = parts[index].document, onReady = ready)
        } else if (text.length > MessageBlockSize && cache != null) {
            LongMessage(cache, text, paragraph, style, onReady = ready)
        } else ParagraphText(text, paragraph, style)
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
                Column(transition?.region(page.range.first)?.modifier ?: Modifier) {
                    InlinePage(id, prepared, message, "$source · 第 ${index + 1} 页", scrolling) { actions() }
                }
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
        PageSlot(folded, Modifier.fillMaxWidth()) {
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
        if (!folded) {
            Spacer(Modifier.height(6.dp))
            actions()
        }
    }
}

// 折叠行决定列表占位，网页在同一位置按自己的高度加载。就绪后只展开外层视口。
@Composable
internal fun PageSlot(folded: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier) {
        val layer = if (folded) Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
            .alpha(0f).clearAndSetSemantics { } else Modifier.fillMaxWidth()
        Box(layer) { content() }
        if (folded) HtmlCodeLine()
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
