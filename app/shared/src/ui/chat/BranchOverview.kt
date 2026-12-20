package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.domain.chat.BranchTree
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun BranchOverview(chat: Conversation, close: () -> Unit) {
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) { close() }
    val rows = remember(chat.tree) { chat.tree.rows() }
    val path = chat.messages.mapTo(mutableSetOf()) { it.id }
    val current = chat.messages.lastOrNull()?.id
    val scroll = rememberLazyListState((rows.indexOfFirst { it.node.message.id == current } - 3).coerceAtLeast(0))
    Column(Modifier.fillMaxSize().background(PageSurface).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().height(ToolbarHeight)) {
            IconButton(close, Modifier.align(Alignment.CenterStart)) { Glyph(AppIcons.ChevronLeft, "返回聊天") }
            Text("分支总览", Modifier.align(Alignment.Center), style = LocalTextStyle.current.merge(OverviewTitleStyle))
        }
        LazyColumn(Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth(), state = scroll, contentPadding = PaddingValues(14.dp)) {
            items(rows, key = { it.node.message.id }) { row ->
                val message = row.node.message
                val selected = message.id == current
                val onPath = message.id in path
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (!selected) chat.select(row.node.target, message.id)
                        close()
                    }.treeLines(row, onPath).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.fillMaxWidth().background(if (selected) Soft else Color.Transparent, RoundedCornerShape(BranchRadius))
                            .padding(horizontal = 12.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val preview by produceState("", message) {
                            message.page?.preload()
                            value = message.text
                        }
                        Text(preview, Modifier.weight(1f), style = LocalTextStyle.current.merge(ExcerptTextStyle),
                            color = if (onPath) Ink else Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (selected) Glyph(AppIcons.Check, "当前节点", 20)
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.treeLines(row: BranchTree.Row, onPath: Boolean): Modifier {
    val step = minOf(22.dp, 144.dp / maxOf(1, row.depth))
    val color = if (onPath) Ink else InactiveBranch
    val centerColor = if (onPath) Ink else PageSurface
    val guideColor = SheetHandle
    return drawBehind {
        val x = 10.dp.toPx() + row.depth * step.toPx()
        val y = size.height / 2
        fun line(a: Float, top: Float, b: Float, bottom: Float, tint: Color = color) {
            drawLine(tint, Offset(a, top), Offset(b, bottom), 1.4.dp.toPx())
        }
        for (level in row.guides) {
            val guide = 10.dp.toPx() + level * step.toPx()
            line(guide, 0f, guide, size.height, guideColor)
        }
        if (row.startsFork) {
            line(x - step.toPx(), 0f, x - step.toPx(), y)
            line(x - step.toPx(), y, x, y)
        } else if (row.node.message.parentId != 0) {
            line(x, 0f, x, y)
        }
        if (row.node.children.isNotEmpty()) line(x, y, x, size.height)
        val center = Offset(x, y)
        drawCircle(centerColor, 5.dp.toPx(), center)
        drawCircle(color, 5.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
    }.padding(start = 20.dp + step * row.depth)
}
