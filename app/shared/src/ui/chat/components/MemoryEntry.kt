package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.summary.Compression
import io.github.kineks0_0.luminaweave.ui.art.LocalChatBars
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun MemoryEntry(record: MemorySummary, height: State<Int>, showVersion: Boolean, source: () -> Unit) {
    val label = buildString {
        append(record.label)
        if (showVersion) append(" · 版本 ${record.version}")
        if (record.stale) append(" · 已停用")
    }
    var open by remember(record.version) { mutableStateOf(false) }
    val measure = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(SummaryTextStyle)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = RowPadding)) {
        val width = constraints.maxWidth
        val lines = measure.measure(record.text, style, constraints = Constraints(maxWidth = width))
        val inline = lines.size.height * 3 <= height.value
        Column {
            Row(Modifier.fillMaxWidth().clickable { if (inline) open = !open else source() }.heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically) {
                val compact = LocalChatBars.current?.hintStyle != null
                HintRow {
                    Text(label, Modifier.weight(1f, fill = !compact), color = Muted, fontSize = SectionTextStyle.fontSize)
                    if (compact) Spacer(Modifier.width(Spacing.Xs.size))
                    if (inline) DisclosureArrow(open) else Glyph(AppIcons.ChevronRight, size = IconSizes.Compact)
                }
            }
            Expandable(open && inline) {
                ChatHint(block = true) {
                    Column {
                        Text(record.text, style = style)
                        TextButton(source) { Text("查看来源") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompressionStatus(chat: Conversation, work: Compression, retry: (Boolean) -> Unit) {
    val error = work.error
    Box(Modifier.padding(top = 12.dp)) {
        ChatHint(block = error != null) { CompressionContent(chat, error, retry) }
    }
}

@Composable
private fun CompressionContent(chat: Conversation, error: String?, retry: (Boolean) -> Unit) {
    Column {
        if (error == null) {
            Text("正在压缩记忆…", color = Muted)
        } else {
            Text("记忆压缩失败 · $error", color = Muted)
            val model = chat.memory.model
            val fallback = chat.memory.chatModel?.takeIf { it.id != model?.id }
            if (fallback != null) {
                Text("记忆压缩模型 ${chat.library.modelLabel(model?.id)}", color = Muted, fontSize = NoteTextStyle.fontSize)
                Text("聊天模型 ${chat.library.modelLabel(fallback.id)}", color = Muted, fontSize = NoteTextStyle.fontSize)
            }
            Row {
                TextButton({ retry(false) }, enabled = model != null && !chat.busy) { Text("重试") }
                if (fallback != null) TextButton({ retry(true) }, enabled = !chat.busy) { Text("本次改用聊天模型") }
            }
        }
    }
}
