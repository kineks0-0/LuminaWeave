package io.github.kineks0_0.luminaweave.ui.plugins.web

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreferences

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

@Composable
internal expect fun WebMonitor(preferences: WebPreferences, developer: Boolean)

@Composable
internal expect fun WebStatsButton(source: String, fullScreen: Boolean)

@Composable
internal expect fun WebPanelScope(settings: TavernWebSettings, content: @Composable () -> Unit)

@Composable
internal expect fun WebPanel(
    html: String, scripts: Boolean, source: String, click: ((Int) -> Unit)?,
    pageKey: PageKey? = null, tavern: TavernWebSettings? = null, bridge: WebBridge? = null,
    scrolling: Boolean = false, preloading: Boolean = false, paused: Boolean = false,
    onReady: (() -> Unit)? = null, fallback: @Composable () -> Unit
)
