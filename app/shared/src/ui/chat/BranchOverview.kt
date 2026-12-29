package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.BranchComparison
import io.github.kineks0_0.luminaweave.domain.chat.BranchTree
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun BranchOverview(chat: Conversation, log: MemoryLog, close: () -> Unit) {
    val tree = chat.tree
    val current = chat.transcriptPath.lastOrNull()?.id
    val path = remember(tree, current) { chat.transcriptPath.mapTo(mutableSetOf()) { it.id } }
    var expanded by remember(chat) { mutableStateOf(emptySet<String>()) }
    var comparison by remember(chat) { mutableStateOf<Branch?>(null) }
    val rows = remember(tree, current, expanded) { tree.rows(current, expanded) }
    val index = remember(rows) { rows.indexOfFirst { it.entry is BranchTree.Message && it.entry.node.id == current } }
    val scroll = rememberLazyListState((index - 2).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val scrollMotion = motionTween<Float>(TransitionMillis)
    val step = remember(rows) { minOf(NestedInset, TouchTarget * 2 / maxOf(1, rows.maxOfOrNull { it.depth } ?: 0)) }
    DetailPage("分支总览", close, contentInset = Spacing.Md.size, actions = {
        if (index >= 0) TextButton({
            scope.launch { scroll.animateScrollToItem(index, -scroll.layoutInfo.viewportSize.height / 3) }
        }, Modifier.semantics { contentDescription = "定位当前消息" }) { Text("定位") }
    }) {
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = PageInset)) {
            items(rows, key = { it.entry.key }) { row ->
                val entry = row.entry
                val onPath = when (entry) {
                    is BranchTree.Message -> entry.node.id in path
                    is BranchTree.Fold -> !entry.branches && entry.anchor in path
                    is BranchTree.Ending -> entry.branch == chat.active
                }
                val motion = Modifier.animateItem(
                    fadeInSpec = motionTween(FeedbackMillis), placementSpec = motionTween(TransitionMillis),
                    fadeOutSpec = motionTween(PressMillis)
                )
                Row(motion.fillMaxWidth().background(PageSurface).treeLines(row, onPath, step),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (entry is BranchTree.Fold) {
                        val open = entry.key in expanded
                        FoldButton(entry, open) {
                            expanded = if (open) expanded - entry.key else expanded + entry.key
                            // 底部展开时，把新出现的第一条消息一起带入视野。
                            val layout = scroll.layoutInfo
                            val button = layout.visibleItemsInfo.firstOrNull { it.key == entry.key }
                            if (!open && button != null && button.offset + button.size * 2 > layout.viewportEndOffset) {
                                val distance = button.offset - layout.viewportEndOffset / 2
                                scope.launch { scroll.animateScrollBy(distance.toFloat(), scrollMotion) }
                            }
                        }
                    } else {
                        val message = (entry as? BranchTree.Message)?.node?.message
                        val target = checkNotNull(entry.target)
                        val selected = message != null && message.id == current
                        val label = if (message != null) originalText(message)
                            else if (target.messages.isEmpty()) "空白分支" else "分支在此结束"
                        BranchMessage(label, onPath, selected) {
                            if (!selected) chat.select(target, message?.id ?: 0)
                            close()
                        }
                        if (target != chat.active && (entry !is BranchTree.Message || entry.choice)) {
                            OutlinedButton({ comparison = target },
                                Modifier.semantics { contentDescription = "对照，${label.take(32)}" },
                                contentPadding = PaddingValues(horizontal = Spacing.Md.size, vertical = Spacing.Xs.size)) {
                                Text("对照", style = TypeScale.Caption)
                            }
                        }
                    }
                }
            }
        }
    }
    DetailOverlay(comparison) { target ->
        // 回看时固定已读前缀，跟随末尾时接收新回复。切换的退场动画仍展示原来的两条路线。
        val (origin, messages) = remember(target) { chat.active to chat.messages }
        val preview by remember(target) { derivedStateOf { BranchComparison(messages, target) } }
        val memory by remember(target, log) { derivedStateOf { BranchMemory(chat, log, origin, messages.size, target) } }
        BranchComparisonPage(preview, memory, back = { comparison = null }) {
            chat.select(target)
            close()
        }
    }
}

@Composable
internal fun originalText(message: ChatMessage): String {
    if (message.page?.loaded != false) return message.text
    val text by produceState("", message) {
        message.page.preload()
        value = message.text
    }
    return text
}

@Composable
private fun RowScope.BranchMessage(text: String, onPath: Boolean, selected: Boolean, click: () -> Unit) {
    Row(Modifier.weight(1f).padding(vertical = Spacing.Xs.size)
        .background(if (selected) Soft else Color.Transparent, RoundedCornerShape(BranchRadius))
        .clickable(role = Role.Button, onClick = click).heightIn(min = TouchTarget)
        .padding(horizontal = Spacing.Md.size, vertical = Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = ExcerptTextStyle, color = if (onPath) Ink else Muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (selected) {
            Spacer(Modifier.width(Spacing.Xs.size))
            Glyph(AppIcons.Check, size = IconSizes.Small)
            Text("当前", style = TypeScale.Caption)
        }
    }
}

@Composable
private fun FoldButton(fold: BranchTree.Fold, open: Boolean, click: () -> Unit) {
    val label = when {
        fold.branches -> if (open) "收起其他分支" else "另有 ${fold.count} 条分支"
        open -> "收起 ${fold.count} 条消息"
        else -> "展开 ${fold.count} 条消息"
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = click)
        .heightIn(min = TouchTarget).padding(horizontal = Spacing.Md.size),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = NoteTextStyle)
        DisclosureArrow(open, vertical = true)
    }
}

@Composable
private fun Modifier.treeLines(row: BranchTree.Row, onPath: Boolean, step: Dp): Modifier {
    val color = if (onPath) Ink else Muted
    val surface = PageSurface
    val guideColor = SheetHandle
    val node = (row.entry as? BranchTree.Message)?.node
    val fold = row.entry as? BranchTree.Fold
    val continuation = fold?.branches == false
    return drawBehind {
        val inset = Spacing.Md.size.toPx()
        val x = inset + row.depth * step.toPx()
        val y = size.height / 2
        val width = StrokeWidth.Thin.toPx()
        fun line(a: Float, top: Float, b: Float, bottom: Float, tint: Color = color) {
            drawLine(tint, Offset(a, top), Offset(b, bottom), width)
        }
        for (level in row.guides) {
            val guide = inset + level * step.toPx()
            line(guide, 0f, guide, size.height, guideColor)
        }
        if (row.startsFork) {
            line(x - step.toPx(), 0f, x - step.toPx(), y)
            line(x - step.toPx(), y, x, y)
        } else if (continuation || (node != null && node.message.parentId != 0)) {
            line(x, 0f, x, y)
        }
        if (continuation || (node != null && (node.children.isNotEmpty() || node.references > 1))) {
            line(x, y, x, size.height)
        }
        val center = Offset(x, y)
        if (fold != null) {
            drawCircle(surface, Spacing.Sm.size.toPx(), center)
            drawCircle(color, Spacing.Xxs.size.toPx(), center)
        } else {
            val radius = Spacing.Xs.size.toPx() + width
            drawCircle(if (onPath) color else surface, radius, center)
            drawCircle(color, radius, center, style = Stroke(width))
        }
    }.padding(start = Spacing.Xxl.size + step * row.depth)
}
