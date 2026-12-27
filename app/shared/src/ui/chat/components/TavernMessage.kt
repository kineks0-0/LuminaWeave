package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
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
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.plugins.WebPanel
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TavernMessage(
    text: String, message: ChatMessage, pages: List<TavernPage>, source: String,
    replyKey: PageKey?, modifier: Modifier, scrolling: Boolean
) {
    val web = LocalTavernWeb.current
    SideEffect { web.hasPages = true }
    var opened by remember { mutableStateOf<TavernPage?>(null) }
    var raw by remember { mutableStateOf(false) }
    val style = LocalTextStyle.current.merge(LocalStyles.current.message(false))
    val paragraph = if (ChatStyles.reply.enabled && !ChatStyles.wrapReply) Modifier.replyBubble() else Modifier
    val parts = remember(text, pages) {
        (0..pages.size).map { i ->
            val start = if (i == 0) 0 else pages[i - 1].range.last + 1
            text.substring(start, pages.getOrNull(i)?.range?.first ?: text.length).trim()
        }
    }
    // 识别完成后，正文片段仍在异步排版。保留整条回复高度直到所有片段就绪。
    val pending = remember(parts) { parts.indices.filter { parts[it].isNotEmpty() }.toMutableStateList() }
    val body = if (replyKey == null) modifier else modifier.pageSize(replyKey, ready = pending.isEmpty())
    @Composable fun part(index: Int) {
        if (parts[index].isNotEmpty()) CompositionLocalProvider(LocalMessageSegment provides index) {
            MarkdownBody(parts[index], paragraph, style,
                onReady = if (replyKey != null && index in pending) ({ pending.remove(index) }) else null)
        }
    }
    Column(body, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((index, page) in pages.withIndex()) {
            part(index)
            val inline = replyKey != null
            if (inline) {
                val id = replyKey.copy(index = index, pageCount = pages.size)
                InlinePage(id, pages, message, "$source · 第 ${index + 1} 页", scrolling)
            }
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
    return WebBridge("(data, post) => ($script)(data, ${message.id}, post)", data, message = message, pageIndex = index) { action ->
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
private fun InlinePage(id: PageKey, pages: List<TavernPage>, message: ChatMessage, source: String, scrolling: Boolean) {
    val index = requireNotNull(id.index)
    val page = pages[index]
    var visible by remember { mutableStateOf(false) }
    val web = LocalTavernWeb.current
    val limits = requireNotNull(web.height)
    if (visible && web.performance.preload > 0) DisposableEffect(web, id, pages) {
        val position = message.id to index
        web.visiblePages[position] = pages
        onDispose { web.visiblePages.remove(position) }
    }
    Box(Modifier.fillMaxWidth().heightIn(limits.first.dp, limits.last.dp).onGloballyPositioned {
        visible = !it.boundsInWindow().isEmpty
    }.pageTransition(id, visible && !scrolling && web.performance.animate), propagateMinConstraints = true) {
        if (visible && LocalTavernWeb.current.session?.loading != true) WebPanel(page.html, !page.isolated, source, click = null, pageKey = id, bridge = page.bridge(message),
            tavern = LocalTavernWeb.current, scrolling = scrolling) {
            ChatHint(enabled = !ChatStyles.wrapReply) { Text("网页加载失败", style = NoteTextStyle) }
        }
        else Spacer(Modifier.fillMaxWidth().pageSize(id, ready = false))
    }
}

// 网页始终按实际尺寸排版，只有外层裁剪区域随动画变化。
@Composable
internal fun Modifier.pageTransition(id: PageKey, enabled: Boolean): Modifier {
    val duration = TransitionMillis * LocalMotionScale.current
    val animate = enabled && duration > 0
    val index = requireNotNull(id.index)
    DisposableEffect(id) { onDispose { id.reply.transition(index, 0) } }
    var target by remember(id) { mutableStateOf(IntSize.Zero) }
    val width = target.width
    val height = if (animate) key(id, width) {
        animateIntAsState(target.height, tween(duration, easing = LinearOutSlowInEasing))
    } else null
    // 滚动时只暂停动画，保持布局节点挂载。
    return clipToBounds().layout { measurable, constraints ->
        val page = measurable.measure(constraints)
        val shown = if (height != null && page.width == width) {
            constraints.constrainHeight(height.value)
        } else page.height
        id.reply.transition(index, page.height - shown)
        layout(page.width, shown) { page.place(0, 0) }
    }.onSizeChanged { target = it }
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
