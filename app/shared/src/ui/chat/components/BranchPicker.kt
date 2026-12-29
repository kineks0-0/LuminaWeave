package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.BranchTree
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.render.HintRow
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun BranchPicker(chat: Conversation, choices: List<BranchTree.Node>, message: ChatMessage, expand: () -> Unit) {
    val index = choices.indexOfFirst { it.id == message.id }
    HintRow {
        IconButton({ chat.select(choices[index - 1].target) }, enabled = index > 0) {
            Glyph(AppIcons.ChevronLeft, "上一分支", 18, LocalContentColor.current)
        }
        Text("${index + 1} / ${choices.size}", Modifier.clickable(onClick = expand).padding(10.dp), color = Ink)
        IconButton({ chat.select(choices[index + 1].target) }, enabled = index < choices.lastIndex) {
            Glyph(AppIcons.ChevronRight, "下一分支", 18, LocalContentColor.current)
        }
    }
}

@Composable
internal fun NewBranchDivider(expand: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = expand).padding(vertical = RowPadding),
        verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        HintRow {
            Glyph(AppIcons.Branch, size = 18)
            Text("新分支", Modifier.padding(horizontal = 10.dp), fontWeight = Title)
        }
        HorizontalDivider(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BranchChoices(
    chat: Conversation, message: ChatMessage, choices: List<BranchTree.Node>,
    overview: () -> Unit, close: () -> Unit
) {
    for (choice in choices) {
        if (!pageReady(choice.message.page) || !pageReady(choice.target.messages.last().page)) return
    }
    val asSheet = remember(message.id) {
        choices.size > 2 || choices.any { it.message.text.length > 22 || '\n' in it.message.text }
    }
    val content = @Composable {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Branch, size = 19)
            Text("切换分支", Modifier.padding(start = 8.dp).weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
            TextButton({ close(); overview() }) {
                Text("分支总览")
                Glyph(AppIcons.ChevronRight, size = 16)
            }
        }
        for (option in choices) {
            val selected = option.id == message.id
            Row(
                Modifier.fillMaxWidth().clickable { close(); chat.select(option.target) }.padding(vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    val first = option.message
                    val last = option.target.messages.last()
                    Text(first.text.lineSequence().first(), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, lineHeight = ExcerptTextStyle.lineHeight)
                    if (last.id != first.id || '\n' in first.text || first.text.length > 32) {
                        Row(Modifier.padding(top = 4.dp)) {
                            Text("末尾 · ", color = Muted, fontSize = NoteTextStyle.fontSize)
                            Text(last.text.trimEnd().substringAfterLast('\n'), color = Muted,
                                fontSize = NoteTextStyle.fontSize, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                        }
                    }
                }
                if (selected) Glyph(AppIcons.Check, "当前分支", 20)
                else Glyph(AppIcons.ChevronRight, size = 18, tint = Muted)
            }
        }
    }
    if (asSheet) {
        PanelSheet(onDismissRequest = close) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SheetInset, vertical = RowPadding)) { content() }
        }
    } else {
        Column(Modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(PanelRadius)).padding(horizontal = 14.dp)) { content() }
    }
}
