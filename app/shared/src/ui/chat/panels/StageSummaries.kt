package io.github.kineks0_0.luminaweave.ui.chat.panels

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
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.plugin.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.ui.chat.SummarySources
import io.github.kineks0_0.luminaweave.ui.chat.originalText
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun StageSummaries(
    state: AppState, history: SummaryHistory, target: Int?, idle: Boolean, visit: (Int) -> Unit
) {
    val chat = state.current
    var query by remember(target) {
        val index = history.context.path.indexOfFirst { it.id == target }
        mutableStateOf(if (index < 0) "" else (index + 1).toString())
    }
    val index = query.toIntOrNull()?.minus(1)?.takeIf { it in history.context.path.indices }
    val trace = index?.let(history::trace)
    var preview by remember { mutableStateOf<RecompressionPlan?>(null) }
    var editing by remember { mutableStateOf<MemorySummary?>(null) }
    var versions by remember { mutableStateOf<List<MemorySummary>?>(null) }
    var source by remember(history.branch) { mutableStateOf<MemorySummary?>(null) }
    var original by remember(index) { mutableStateOf(false) }
    if (history.at > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppTextField(query, { query = it.filter(Char::isDigit) }, Modifier.weight(1f),
                label = { Text("消息序号") }, placeholder = { Text("1–${history.at}") },
                isError = query.isNotEmpty() && index == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true)
            if (index != null) TextButton({ original = true }) { Text("查看原文") }
            if (query.isNotEmpty()) TextButton({ query = "" }) { Text("全部") }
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
    }
    val rows = if (trace != null) listOfNotNull(trace.used, trace.stage?.takeUnless { trace.skipped }).distinct() else
        history.current.filter { it.kind != SummaryKind.Overview }.sortedByDescending { it.covered }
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
            if (trace?.hidden != true && !chat.inHistory) {
                TextButton({ preview = history.plan(setOf(record.version)) }, enabled = idle) {
                    Text(if (record.kind == SummaryKind.Merge) "重建概述" else "预览重压")
                }
            }
            if (previous.isNotEmpty()) TextButton({ versions = previous }) { Text("旧版") }
        }
        HorizontalDivider()
    }
    if (trace?.first != null && trace.first !in rows) {
        TextButton({ source = trace.first }) { Text("首次覆盖 · ${trace.first.label} · 版本 ${trace.first.version}") }
    }
    source?.let { SummarySources(history, it, index) { source = null } }
    preview?.let { plan ->
        CardSheet("确认重压范围", { preview = null }) {
            for (step in plan.steps) {
                val text = if (step.read.isEmpty()) "重建 · ${step.record.label}" else "重读 · ${MemorySource(step.read).label}"
                Text(text, Modifier.padding(vertical = Spacing.Sm.size), style = RowTextStyle)
                step.reference?.let { Text("相邻参考 · ${MemorySource(it).label}", style = NoteTextStyle) }
            }
            for (record in plan.retained) Text("保留 · ${record.label}", style = SectionTextStyle)
            val end = (plan.steps.map { it.record } + plan.retained).maxOfOrNull { it.covered } ?: 0
            if (end < plan.at) Text("原文保留 · ${MemorySource(end until plan.at).label}", style = SectionTextStyle)
            if (plan.steps.any { it.record.manual }) Text("重压会替换手动修正，可在旧版中回看。", style = NoteTextStyle)
            Spacer(Modifier.height(RowPadding))
            PrimaryButton({ preview = null; state.recompress(plan) }, Modifier.fillMaxWidth().height(ItemHeight),
                enabled = idle && !chat.busy && chat.memory.model != null) { Text("确认重压") }
        }
    }
    versions?.let { records ->
        CardSheet("旧版摘要", { versions = null }) {
            for (record in records) {
                Text("版本 ${record.version} · 第 ${record.at} 条后", style = NoteTextStyle)
                Text(record.text, Modifier.padding(top = RowPadding), style = SummaryTextStyle)
                TextButton({ versions = null; source = record }) { Text("查看来源") }
            }
        }
    }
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
