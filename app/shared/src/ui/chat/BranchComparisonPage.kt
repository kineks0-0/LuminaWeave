package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.domain.chat.BranchComparison
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.components.Action
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun BranchComparisonPage(preview: BranchComparison, back: () -> Unit, switch: () -> Unit) {
    var reading by remember(preview.target) { mutableStateOf<Boolean?>(null) }
    DetailPage("分支对照", back) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = PageInset)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                    Glyph(AppIcons.Branch, size = IconSizes.Small, tint = Muted)
                    Text(if (preview.fork == null) "会话开始" else "共同分叉点", style = NoteTextStyle)
                }
                preview.fork?.let { ForkMessage(it) }
                HorizontalDivider(Modifier.padding(vertical = Spacing.Lg.size))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PageInset)) {
                    BranchColumn(preview.current, true) { reading = true }
                    BranchColumn(preview.other, false) { reading = false }
                }
            }
        }
        HorizontalDivider()
        Box(Modifier.padding(vertical = RowPadding)) { Action("切换到对照分支", switch) }
    }
    DetailOverlay(reading) { current ->
        val messages = if (current) preview.current else preview.other
        DetailPage(if (current) "当前分支原文" else "对照分支原文", { reading = null }) {
            LazyColumn(contentPadding = PaddingValues(vertical = RowPadding), verticalArrangement = Arrangement.spacedBy(Spacing.Lg.size)) {
                items(messages, key = { it.id }) { message ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.fromUser) Alignment.TopEnd else Alignment.TopStart) {
                        val bubble = if (message.fromUser) Modifier.padding(start = PageInset)
                            .background(Soft, RoundedCornerShape(MessageBubbleRadius))
                            .padding(horizontal = BubbleHorizontalPadding, vertical = BubbleVerticalPadding) else Modifier
                        SelectionContainer { Text(originalText(message), bubble, style = ReadingTextStyle) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ForkMessage(message: ChatMessage) {
    var expanded by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    val toggle = if (overflow || expanded) Modifier.clickable { expanded = !expanded } else Modifier
    Row(Modifier.fillMaxWidth().then(toggle).padding(top = Spacing.Sm.size), verticalAlignment = Alignment.CenterVertically) {
        Text(originalText(message), Modifier.weight(1f), style = RowTextStyle, maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis, onTextLayout = { overflow = it.hasVisualOverflow })
        if (overflow || expanded) DisclosureArrow(expanded, vertical = true)
    }
}

@Composable
private fun RowScope.BranchColumn(messages: List<ChatMessage>, current: Boolean, read: () -> Unit) {
    val label = if (current) "当前分支" else "对照分支"
    Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
            val dot = if (current) Modifier.background(Ink, CircleShape) else Modifier.border(StrokeWidth.Thin, Muted, CircleShape)
            Spacer(Modifier.size(Spacing.Md.size).then(dot))
            Text(label, style = TypeScale.Compact, fontWeight = Title)
        }
        Spacer(Modifier.height(Spacing.Sm.size))
        if (messages.isEmpty()) {
            Text(if (current) "正读到这里" else "分支在此结束", style = SectionTextStyle)
            return@Column
        }
        Text(originalText(messages.first()), style = TypeScale.Label, maxLines = 5, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = read)
            .semantics { contentDescription = "查看${label}原文" }.heightIn(min = TouchTarget),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (messages.size > 1) "后续 ${messages.size - 1} 条" else "查看原文", style = NoteTextStyle)
            Glyph(AppIcons.ChevronRight, size = IconSizes.Small, tint = Muted)
        }
        if (messages.size > 1) {
            Text(originalText(messages.last()), style = TypeScale.Label, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
    }
}
