package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSnapshot
import io.github.kineks0_0.luminaweave.app.plugins.render
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPerformance
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreferences
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreview
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException

internal expect val supportsWebPanels: Boolean

internal data class PageKey(val reply: TavernPageSizes.Reply, val index: Int? = null, val pageCount: Int = 1, val preview: Boolean = false) {
    val revision get() = reply.frame.revision
    val fromEnd get() = pageCount - requireNotNull(index)
    val frame get() = if (preview && index != null) reply.frame.copy(index = index) else null
    fun keepLatest(latest: Int?, limit: Int?) =
        limit != null && reply.message == latest && (limit == 0 || fromEnd <= limit)
}

internal fun Modifier.pageSize(key: PageKey, ready: Boolean) = layout { measurable, constraints ->
    val cached = if (ready) null else key.reply.placeholder(key.index, constraints.maxWidth)
        ?: if (key.index != null && !key.reply.fromStream) 200.dp.roundToPx() else null
    val bounds = if (cached != null && key.index != null) {
        val height = constraints.constrainHeight(cached)
        constraints.copy(minHeight = height, maxHeight = height)
    } else constraints
    val child = measurable.measure(bounds)
    if (ready) key.reply.record(key.index, IntSize(child.width, child.height))
    layout(child.width, constraints.constrainHeight(cached ?: child.height)) { child.place(0, 0) }
}

internal data class TavernWebSettings(
    val height: IntRange?, val restrictNetwork: Boolean, val session: TavernSession? = null,
    val dependencies: Set<WebDependency> = WebDependency.entries.toSet(),
    val performance: WebPerformance = WebPerformance(),
    val preview: WebPreview = WebPreview(),
    val keepLatestLimit: Int? = null
) {
    val visiblePages = mutableStateMapOf<Pair<Int, Int>, MessageDisplay.Prepared>()
    var hasPages by mutableStateOf(false)
}

@Composable
internal expect fun WebMonitor(preferences: WebPreferences, developer: Boolean)

@Composable
internal expect fun WebStatsButton(source: String, fullScreen: Boolean)

internal class WebBridge(
    val script: String, val data: TavernSnapshot, val background: Boolean = false,
    val message: ChatMessage? = null, val pageIndex: Int = 0, val onBounds: ((IntRect) -> Unit)? = null, val action: (String) -> Unit
)
internal val LocalTavernWeb = staticCompositionLocalOf { TavernWebSettings(null, true) }

@Composable
internal expect fun WebPanelScope(settings: TavernWebSettings, content: @Composable () -> Unit)

@Composable
internal expect fun WebPanel(
    html: String, scripts: Boolean, source: String, click: ((Int) -> Unit)?,
    pageKey: PageKey? = null, tavern: TavernWebSettings? = null, bridge: WebBridge? = null,
    scrolling: Boolean = false, preloading: Boolean = false, paused: Boolean = false,
    onReady: (() -> Unit)? = null, fallback: @Composable () -> Unit
)

@Composable
internal fun PluginContent(
    view: SelectedView,
    roles: Map<String, Role>,
    message: ChatMessage? = null,
    chatId: Int? = null,
    messages: PluginContext? = null,
    click: (ViewAction) -> Unit,
    fallback: @Composable () -> Unit
) {
    val context = if (message == null) "首页" else "会话 $chatId · 消息 ${message.id}"
    val source = "${view.plugin.name} · $context"
    val names = roles.mapValues { it.value.title }
    val extension = message?.extension(view.plugin.owner)
    // 旧节点立即离开组合，等待脚本时不复用上一条消息的选项。
    key(view, chatId, names, message?.id, message?.contentRevision, message?.text, extension) {
        var layout by remember { mutableStateOf<PluginLayout?>(null) }
        var loading by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            try {
                layout = view.render(names, message?.text, message?.contentRevision ?: 0, extension, context, messages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write(source, "渲染失败，已回退：${e.message}", "ERROR")
                layout = null
            } finally {
                loading = false
            }
        }
        val page = layout
        if (page == null) {
            if (loading && view.slot != ViewSlot.Reply) LinearProgressIndicator(Modifier.fillMaxWidth()) else fallback()
        } else RenderPage(page, view.slot, roles, source, click)
    }
}

@Composable
private fun RenderPage(page: PluginLayout, slot: ViewSlot, roles: Map<String, Role>, source: String, click: (ViewAction) -> Unit) {
    val dispatch: (Int) -> Unit = { index -> page.actions.getOrNull(index)?.let(click) }
    val native: @Composable () -> Unit = {
        val surface = if (slot == ViewSlot.Reply) Modifier else
            Modifier.fillMaxSize().background(PageSurface).verticalScroll(rememberScrollState()).padding(horizontal = PageInset)
        Box(surface) { NativeNode(page.body, roles, dispatch) }
    }
    if (page.html == null) native()
    else Box(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(GridCardRadius))) {
        if (slot == ViewSlot.Chat) Portrait(roles.getValue("current"), Modifier.matchParentSize())
        WebPanel(page.html, scripts = true, source = source, click = dispatch, fallback = native)
    }
}

@Composable
private fun NativeNode(node: ViewNode, roles: Map<String, Role>, click: (Int) -> Unit) {
    val modifier = Modifier.fillMaxWidth().then(
        if (node.action != null && node.type != "button") Modifier.clickable { click(node.action) } else Modifier
    )
    val gap = Arrangement.spacedBy(10.dp)
    when (node.type) {
        "column" -> Column(modifier, verticalArrangement = gap) {
            for (child in node.children) NativeNode(child, roles, click)
        }
        "grid", "row" -> Column(modifier, verticalArrangement = gap) {
            val columns = if (node.type == "grid") 2 else node.children.size
            for (row in node.children.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                    for (child in row) Box(Modifier.weight(1f)) { NativeNode(child, roles, click) }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
        "stack" -> Box(modifier) { for (child in node.children) NativeNode(child, roles, click) }
        "portrait" -> BoxWithConstraints(modifier) {
            Portrait(roles.getValue(requireNotNull(node.role)), Modifier.fillMaxWidth()
                .height(minOf(maxWidth / .85f, 220.dp)).clip(RoundedCornerShape(GridCardRadius)))
        }
        "title" -> Text(node.text, modifier, style = SubheadingStyle)
        "text" -> Text(node.text, modifier, style = ReplyMessageStyle)
        "button" -> Button({ click(requireNotNull(node.action)) }, modifier,
            colors = ButtonDefaults.buttonColors(containerColor = Soft, contentColor = Ink),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) { Text(node.text, style = RowTextStyle) }
    }
}
