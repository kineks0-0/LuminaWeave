package io.github.kineks0_0.luminaweave.ui.chat.components.message

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernPage
import io.github.kineks0_0.luminaweave.ui.plugins.web.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.plugins.web.PageKey
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebPanel
import io.github.kineks0_0.luminaweave.ui.render.webReply
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay

private data class Neighbor(val key: PageKey, val message: ChatMessage, val page: TavernPage, val source: String)

@Composable
internal fun PreloadTavernPages(chat: Conversation, scroll: LazyListState, display: MessageDisplay, messages: List<ChatMessage>) {
    val web = LocalTavernWeb.current
    val count = web.performance.preload
    val limits = web.height ?: return
    val session = web.session ?: return
    if (count == 0 || !web.preview.canPreload || session.loading || scroll.isScrollInProgress) return
    val frontend = chat.tavernFrontend ?: return
    val density = LocalDensity.current
    val layout = TavernPageSizes.Layout(frontend, limits, density.density, density.fontScale, web.dependencies, web.restrictNetwork, session.active(), ChatStyles.webLayout())
    val visible = web.visiblePages.toMap()
    val range by remember(scroll) {
        derivedStateOf {
            val items = scroll.layoutInfo.visibleItemsInfo
            if (items.isEmpty()) null else items.first().index..items.last().index
        }
    }
    val window = range ?: return
    val forward = scroll.lastScrolledForward
    var neighbors by remember { mutableStateOf(emptyList<Neighbor>()) }
    LaunchedEffect(window, visible, forward, layout, messages, chat.scripts, chat.renderers, count) {
        neighbors = emptyList()
        delay(120)
        val results = mutableListOf<Neighbor>()
        val parsed = mutableMapOf<Int, List<Neighbor>>()
        suspend fun pages(index: Int): List<Neighbor> = parsed.getOrPut(index) {
            val message = messages[index]
            if (message.fromUser || message.interrupted) return@getOrPut emptyList()
            val entry = display.entry(message, messages.lastIndex - index)
            val source = "酒馆 · 会话 ${chat.id} · 消息 ${message.id}"
            val shown = visible.entries.firstOrNull { it.key.first == message.id }?.value
            val prepared = entry.preload(frontend, source, shown) ?: return@getOrPut emptyList()
            val (text, pages) = prepared
            if (pages.isEmpty()) return@getOrPut emptyList()
            val reply = session.pageSizes.reply(chat.id, session.branch.id, message, text,
                layout.copy(scriptPanel = prepared.panelProfile), signature = pages.first().sourceSignature)
            pages.mapIndexed { i, page -> Neighbor(PageKey(reply, i, pages.size, web.preview.enabled), message, page, "$source · 第 ${i + 1} 页") }
        }
        // 先查视口边缘回复中的其余网页，再看相邻的一轮对话。
        for (next in listOf(forward, !forward)) {
            val edge = if (next) minOf(window.last, messages.lastIndex) else window.first
            val step = if (next) 1 else -1
            for (offset in 0..2) {
                if (results.size == count) break
                val i = edge + offset * step
                if (i !in messages.indices) break
                val items = pages(i)
                val indices = visible.keys.filter { it.first == messages[i].id }.map { it.second }
                if (offset == 0 && indices.isEmpty()) continue
                val boundary = if (next) indices.maxOrNull() ?: -1 else indices.minOrNull() ?: items.size
                for (item in if (next) items else items.asReversed()) {
                    if (results.size == count) break
                    if ((requireNotNull(item.key.index) - boundary) * step <= 0) continue
                    results.add(item)
                }
            }
        }
        neighbors = results
    }
    for (item in neighbors) key(item.key) {
        BoxWithConstraints(Modifier.padding(horizontal = TranscriptInset).alpha(0f).webReply().fillMaxWidth().clearAndSetSemantics {}
            .layout { measurable, constraints ->
                val child = measurable.measure(constraints.copy(minHeight = 0))
                layout(1, 1) { child.place(0, 0) }
            }.heightIn(limits.first.dp, limits.last.dp), propagateMinConstraints = true) {
            val frame = item.key.frame?.let { session.frames.sizes[it] }
            if (frame?.width == constraints.maxWidth && frame.layout == layout.profile) return@BoxWithConstraints
            WebPanel(item.page.html, !item.page.isolated, item.source, null, item.key, web, item.page.bridge(item.message),
                preloading = true, fallback = {})
        }
    }
}
