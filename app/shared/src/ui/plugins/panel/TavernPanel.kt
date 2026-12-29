package io.github.kineks0_0.luminaweave.ui.plugins.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.TavernPanelLayout
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.platform.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.settings.plugin.variableRows
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalTavernPanel = compositionLocalOf<TavernPanel?> { null }

internal class TavernPanel(private val state: AppState, val session: TavernSession, val scripts: Boolean) {
    val layout get() = state.tavernPanelLayout
    val variables by derivedStateOf(structuralEqualityPolicy()) {
        session.branch.tavernFrames.run { initial != null || stats.isNotEmpty() }
    }
    val available get() = layout != TavernPanelLayout.Hidden && (scripts || variables)
    var collapsed by mutableStateOf(false)
    var tools by mutableStateOf(false)
    var bounds by mutableStateOf<IntRect?>(null)
    var viewing by mutableStateOf<ChatMessage?>(null)
    val showingVariables get() = !scripts || (session.showVariables || viewing != null) && variables
    val bare get() = !showingVariables && !collapsed && !tools

    @Composable
    fun size(): DpSize = with(LocalDensity.current) {
        val area = bounds
        when {
            collapsed -> DpSize(124.dp, 44.dp)
            showingVariables -> DpSize(304.dp, 224.dp)
            area == null || area.isEmpty -> if (bare) DpSize(40.dp, 40.dp) else DpSize(248.dp, 44.dp)
            bare -> DpSize(maxOf(40.dp, area.width.toDp()), area.height.toDp() + 40.dp)
            else -> DpSize(maxOf(248.dp, area.width.toDp()), area.height.toDp() + 44.dp)
        }
    }

    var position by mutableStateOf<Offset?>(null)
    var anchor by mutableStateOf<ScriptAnchor?>(null)
}

internal data class ScriptAnchor(val owner: Any, val bounds: Rect, val visible: Rect, val full: Boolean)

@Composable
internal fun rememberTavernPanel(state: AppState): TavernPanel? {
    val session = state.tavern.session ?: return null
    val scripts = session.active() && supportsWebPanels && WebDependency.Helper in state.webPreferences.dependencies &&
        session.scripts.any { it.browser }
    return remember(session, scripts) { TavernPanel(state, session, scripts) }
}

@Composable
internal fun FloatingTavernPanel(panel: TavernPanel) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp)) {
        val size = panel.size()
        val width = minOf(maxWidth, size.width)
        val height = minOf(maxHeight, size.height)
        val limit = with(LocalDensity.current) { Offset((maxWidth - width).toPx(), (maxHeight - height).toPx()) }
        fun clamp(p: Offset) = Offset(p.x.coerceIn(0f, limit.x), p.y.coerceIn(0f, limit.y))
        fun position() = clamp(panel.position ?: Offset(limit.x, 0f))
        val drag = Modifier.pointerInput(limit) {
            detectDragGestures { change, delta ->
                change.consume()
                panel.position = clamp(position() + delta)
            }
        }
        TavernPanelCard(panel, Modifier.absoluteOffset { position().round() }.size(width, height), drag)
    }
}

@Composable
internal fun TavernPanelCard(panel: TavernPanel, modifier: Modifier, drag: Modifier = Modifier, full: Boolean = false) {
    val session = panel.session
    val collapsed = !full && panel.collapsed
    val variables = panel.showingVariables
    if (!full && panel.bare) {
        Column(modifier, horizontalAlignment = Alignment.End) {
            IconButton({ panel.tools = true }, Modifier.size(40.dp).then(drag)) {
                Box(Modifier.size(26.dp).background(PanelSurface.copy(alpha = .92f), CircleShape),
                    contentAlignment = Alignment.Center) { Glyph(AppIcons.More, "面板操作", 18) }
            }
            ScriptSlot(panel, false)
        }
        return
    }
    Surface(modifier, shape = RoundedCornerShape(if (full) 0.dp else PanelRadius),
        color = PanelSurface, shadowElevation = if (full) 0.dp else 3.dp) {
        Column {
            Row(Modifier.fillMaxWidth().height(44.dp).then(drag), verticalAlignment = Alignment.CenterVertically) {
                if (collapsed) {
                    Text(if (variables) "变量" else "脚本", Modifier.padding(start = 14.dp), style = RowTextStyle)
                } else {
                    if (panel.scripts && panel.viewing == null) PanelTab("脚本", !variables) { session.showVariables = false }
                    if (panel.variables) PanelTab("变量", variables) { session.showVariables = true }
                }
                Spacer(Modifier.weight(1f))
                if (full) TextButton({ session.panelFullscreen = false }) { Text("关闭") }
                else {
                    if (!collapsed && !variables) IconButton({ panel.tools = false }) {
                        Glyph(AppIcons.More, "隐藏边框", 18)
                    }
                    if (!collapsed) IconButton({ session.panelFullscreen = true }) {
                        Glyph(AppIcons.Expand, "全屏", 18)
                    }
                    IconButton({ panel.collapsed = !collapsed }) {
                        if (collapsed) Glyph(AppIcons.Plus, "展开面板", 18)
                        else Glyph(AppIcons.Minus, "收起面板", 18)
                    }
                }
            }
            if (collapsed) return@Column
            if (variables) {
                val path = session.chat.storyPath
                val frames = session.branch.tavernFrames
                val message = panel.viewing ?: path.lastOrNull()
                val index = if (panel.viewing == null) path.lastIndex else path.indexOf(message)
                if (panel.viewing == null) io.github.kineks0_0.luminaweave.ui.settings.plugin.MvuActions(session)
                MvuPlugin.Panel(frames.stat(message), frames.stat(path.getOrNull(index - 1)))
            } else ScriptSlot(panel, full)
        }
    }
}

// 列表只保留占位，脚本实例在根布局中持续运行。
@Composable
private fun ScriptSlot(panel: TavernPanel, full: Boolean) {
    if (full != panel.session.panelFullscreen) return
    val size = panel.bounds
    val modifier = if (full) Modifier.fillMaxSize() else {
        if (size == null || size.isEmpty) return
        with(LocalDensity.current) { Modifier.size(size.width.toDp(), size.height.toDp()) }
    }
    val owner = remember { Any() }
    DisposableEffect(panel) {
        onDispose { if (panel.anchor?.owner === owner) panel.anchor = null }
    }
    Spacer(modifier.onGloballyPositioned {
        panel.anchor = ScriptAnchor(owner, Rect(it.positionInRoot(), it.size.toSize()), it.boundsInRoot(), full)
    })
}

@Composable
private fun PanelTab(label: String, selected: Boolean, click: () -> Unit) {
    Text(label, Modifier.clickable(onClick = click).padding(horizontal = 12.dp, vertical = 9.dp),
        style = RowTextStyle, color = if (selected) Ink else Muted)
}

@Composable
internal fun GalgameVariables(message: ChatMessage) {
    val panel = LocalTavernPanel.current?.takeIf { it.available } ?: return
    val path = panel.session.chat.storyPath
    val viewing = message.takeIf { !it.interrupted && it != latestReply(path) && panel.variables }
    DisposableEffect(panel, viewing) {
        panel.viewing = viewing
        onDispose { panel.viewing = null }
    }
    if (panel.layout == TavernPanelLayout.Message) {
        TavernPanelCard(panel, Modifier.size(panel.size()))
    }
}

internal fun latestReply(path: List<ChatMessage>) = path.lastOrNull { !it.fromUser && !it.interrupted }

@Composable
internal fun MessageTavernPanel(panel: TavernPanel, message: ChatMessage, latest: Boolean) {
    if (latest) {
        val size = panel.size()
        TavernPanelCard(panel, Modifier.padding(top = 8.dp).size(size))
        return
    }
    val data = remember(panel, message) {
        derivedStateOf(structuralEqualityPolicy()) { panel.session.branch.tavernFrames.stat(message) }
    }.value ?: return
    val rows = remember(data) { variableRows(data, null, false) }
    if (rows.isEmpty()) return
    var expanded by remember(message.contentRevision) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { expanded = !expanded }.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (expanded) "变量快照" else rows.take(2).joinToString("  ·  ") { (path, value) -> "$path  $value" },
                Modifier.weight(1f), color = Muted, style = NoteTextStyle, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Glyph(if (expanded) AppIcons.Minus else AppIcons.ChevronDown,
                if (expanded) "收起快照" else "展开快照", 16, Muted)
        }
        if (expanded) for ((path, value) in rows) Text("$path  $value", style = NoteTextStyle)
    }
}
