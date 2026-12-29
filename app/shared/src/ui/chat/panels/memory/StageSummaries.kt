package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.plugin.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.ui.chat.SummarySources
import io.github.kineks0_0.luminaweave.ui.chat.originalText
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.StageSummaries(
    state: AppState, history: SummaryHistory, target: Int?, idle: Boolean, visit: (Int) -> Unit,
    preview: (RecompressionTarget) -> Unit
) {
    val chat = state.current
    var query by remember(target) {
        val index = history.context.path.indexOfFirst { it.id == target }
        mutableStateOf(if (index < 0) "" else (index + 1).toString())
    }
    val index = query.toIntOrNull()?.minus(1)?.takeIf { it in history.context.path.indices }
    val trace = index?.let(history::trace)
    var editing by remember { mutableStateOf<MemorySummary?>(null) }
    var versions by remember { mutableStateOf<List<MemorySummary>?>(null) }
    var source by remember(history.branch) { mutableStateOf<MemorySummary?>(null) }
    var original by remember(index) { mutableStateOf(false) }
    var locating by remember(target) { mutableStateOf(target != null) }
    val stages = history.current.filter { it.kind != SummaryKind.Overview }.sortedByDescending { it.covered }
    @Composable fun locateButton() {
        if (history.at > 0) TextButton({ locating = true }) {
            Text("按消息序号查看", style = TypeScale.Label)
            Glyph(AppIcons.ChevronRight, size = IconSizes.Small)
        }
    }
    if (!locating && stages.isEmpty()) {
        MemoryEmpty("暂无阶段摘要", stage = true) { locateButton() }
        return
    }
    if (!locating) locateButton()
    else if (history.at > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppTextField(query, { query = it.filter(Char::isDigit) }, Modifier.weight(1f),
                label = { Text("消息序号") }, placeholder = { Text("1–${history.at}") },
                isError = query.isNotEmpty() && index == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true)
            if (index != null) TextButton({ original = true }) { Text("查看原文") }
            TextButton({ query = ""; locating = false }) { Text("全部") }
        }
    }
    if (index != null && trace != null) {
        if (original) CardSheet("第 ${index + 1} 条原文", { original = false }) {
            SelectionContainer { Text(originalText(trace.message), style = SummaryTextStyle) }
        }
        Text(history.context.compact(index).ifBlank { trace.message.text }, style = SummaryTextStyle,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        val detail = when {
            trace.skipped && trace.message.hiddenFromPrompt -> "消息已隐藏，压缩时跳过"
            trace.skipped -> "压缩时已跳过这条消息"
            trace.hidden -> "这条消息未进入提示词"
            trace.first == null && history.current.any { it.kind != SummaryKind.Overview && index in it.range } -> "来源无法确认"
            trace.first == null -> "尚未压缩"
            trace.used == null && trace.stage !in history.valid -> "关联摘要已停用"
            else -> null
        }
        if (detail != null) Text(detail, style = NoteTextStyle)
        if (trace.references.isNotEmpty()) Text("相邻参考 · " + trace.references.joinToString { it.label }, style = NoteTextStyle)
        if (!chat.inHistory && !trace.hidden && !trace.skipped && trace.stage != null &&
            history.originals(trace.stage)?.contains(index) == true) {
            TextButton({ preview(RecompressionTarget(trace.stage, index)) }, enabled = idle) { Text("重新压缩") }
        }
    }
    val rows = if (trace != null) listOfNotNull(trace.used, trace.stage?.takeUnless { trace.skipped }).distinct() else stages
    if (rows.isEmpty() && query.isEmpty()) Text("暂无阶段摘要", style = SectionTextStyle)
    for (record in rows) key(record.version) {
        val valid = record in history.valid
        val previous = history.previous(record)
        var expanded by remember(trace != null) { mutableStateOf(trace != null) }
        Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = Spacing.Sm.size),
            verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
            if (trace != null) {
                val status = when {
                    record == trace.used && record == trace.first -> "当前生效 · 首次覆盖"
                    record == trace.used -> "当前生效"
                    record == trace.first -> "首次覆盖"
                    else -> null
                }
                if (status != null) Text(status, style = NoteTextStyle)
            }
            Text(record.label, style = RowTextStyle, fontWeight = Title)
            if (!valid) Text("已停用，待下次压缩更新", style = NoteTextStyle)
            Text(record.text, style = SummaryTextStyle, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            if (expanded) {
                Text("第 ${record.at} 条后生效 · 版本 ${record.version}", style = NoteTextStyle)
                record.reference?.let { Text("相邻参考 · ${it.label}", style = NoteTextStyle) }
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton({ source = record }) { Text("查看来源") }
            if (expanded) TextButton({ visit(record.start) }) { Text("回看起点") }
            if (valid && !chat.inHistory) TextButton({ editing = record }, enabled = idle && !chat.busy) { Text("编辑") }
            if (trace == null && !chat.inHistory) {
                TextButton({ preview(RecompressionTarget(record)) }, enabled = idle) { Text("重新压缩") }
            }
            if (previous.isNotEmpty()) TextButton({ versions = previous }) { Text("旧版") }
        }
        HorizontalDivider()
    }
    if (trace?.first != null && trace.first !in rows) {
        TextButton({ source = trace.first }) { Text("首次覆盖 · ${trace.first.label} · 版本 ${trace.first.version}") }
    }
    source?.let { record ->
        val action: ((MemorySummary) -> Unit)? = if (chat.inHistory || !idle || trace != null) null
            else { selected -> preview(RecompressionTarget(selected)) }
        SummarySources(history, record, index, action) { source = null }
    }
    versions?.let { SummaryVersions(history, it, index) { versions = null } }
    editing?.let { record ->
        val scope = rememberCoroutineScope()
        var text by remember { mutableStateOf(record.text) }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf(false) }
        CardSheet("编辑摘要", { editing = null }) {
            AppTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 4)
            if (error) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
            TextButton({
                saving = true
                scope.launch {
                    if (chat.memory.edit(history.branch, history.at, record, text)) editing = null else error = true
                    saving = false
                }
            }, enabled = text.isNotBlank() && !saving) { Text("保存") }
        }
    }
}
