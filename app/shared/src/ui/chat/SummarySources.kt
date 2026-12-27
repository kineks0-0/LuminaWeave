package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SummarySources(
    history: SummaryHistory, record: MemorySummary, focus: Int? = null,
    recompress: ((MemorySummary) -> Unit)? = null, close: () -> Unit
) {
    val stack = remember(history.branch, record) { mutableStateListOf(record) }
    val current = stack.last()
    val range = history.originals(current)
    val inputs = history.inputs(current)
    val status = when {
        current !in history.current -> " · 旧版"
        current !in history.valid -> " · 已停用"
        else -> ""
    }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(close, sheetState = sheet) {
        Row(Modifier.fillMaxWidth().padding(horizontal = SheetInset - ActionInset, vertical = Spacing.Sm.size),
            verticalAlignment = Alignment.CenterVertically) {
            if (stack.size > 1) IconButton({ stack.removeAt(stack.lastIndex) }) {
                Glyph(AppIcons.ChevronLeft, "返回上级摘要")
            }
            Column(Modifier.weight(1f).padding(start = ActionInset)) {
                Text(current.label, style = RowTextStyle, fontWeight = Title)
                Text("版本 ${current.version} · 第 ${current.at} 条后生效$status", style = NoteTextStyle)
                if (range != null && current.source == null) Text("旧摘要 · 展示当前原文", style = NoteTextStyle)
            }
            IconButton(close) { Glyph(AppIcons.Close, "关闭来源") }
        }
        HorizontalDivider()
        key(current.version) {
            val initial = if (range != null && focus != null && focus in range) focus - range.first + 1 else 0
            LazyColumn(state = rememberLazyListState(initial), contentPadding = PaddingValues(bottom = PageInset)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = SheetInset, vertical = RowPadding),
                        verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                        SelectionContainer { Text(current.text, style = SummaryTextStyle) }
                        if (recompress != null && current in history.current) {
                            TextButton({ close(); recompress(current) }) { Text("重新压缩") }
                        }
                        if (inputs.isNotEmpty()) {
                            Text(when (current.kind) {
                                SummaryKind.Merge -> "组成阶段"
                                SummaryKind.Cumulative -> "沿用摘要"
                                else -> "参考摘要"
                            }, style = NoteTextStyle)
                            for (input in inputs) PanelRow(AppIcons.Document, input.label, "版本 ${input.version}") {
                                stack.add(input)
                            }
                        }
                        if (inputs.size != current.dependencies.size || range == null &&
                            (current.kind != SummaryKind.Merge || inputs.isEmpty())) {
                            Text("来源无法确认", style = NoteTextStyle)
                        }
                        current.reference?.let { Text("相邻参考 · ${it.label}", style = NoteTextStyle) }
                        if (range != null) {
                            HorizontalDivider(Modifier.padding(vertical = Spacing.Sm.size))
                            Text("当前原文 · ${MemorySource(range).label}", style = RowTextStyle, fontWeight = Title)
                        }
                    }
                }
                if (range != null) items(range.count()) { offset ->
                    val index = range.first + offset
                    val message = history.context.path[index]
                    val source = current.source
                    val note = when {
                        source?.filtered?.get(index)?.isBlank() == true -> " · 压缩时跳过"
                        source != null && message.contentRevision != (source.revisions[index] ?: 0) -> " · 原文已修改"
                        else -> ""
                    }
                    val background = if (index == focus) Modifier.background(Soft) else Modifier
                    Column(Modifier.fillMaxWidth().then(background).padding(horizontal = SheetInset, vertical = RowPadding),
                        verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                        val speaker = history.context.input.speaker(message).ifBlank { if (message.fromUser) "我" else "角色" }
                        Text("第 ${index + 1} 条 · $speaker$note", style = NoteTextStyle)
                        SelectionContainer { Text(originalText(message), style = SummaryTextStyle) }
                    }
                }
            }
        }
    }
}
