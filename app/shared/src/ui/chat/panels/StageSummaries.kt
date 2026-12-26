package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.summary.*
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
    if (history.at > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppTextField(query, { query = it.filter(Char::isDigit) }, Modifier.weight(1f),
                label = { Text("消息序号") }, placeholder = { Text("1–${history.at}") },
                isError = query.isNotEmpty() && index == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true)
            if (index != null) TextButton({ visit(index) }) { Text("查看原文") }
            if (query.isNotEmpty()) TextButton({ query = "" }) { Text("全部") }
        }
    }
    if (index != null && trace != null) {
        Text(history.context.compact(index).ifBlank { trace.message.text }, style = SummaryTextStyle,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        val detail = when {
            trace.hidden -> "这条消息未进入提示词"
            trace.stage == null -> "尚未压缩"
            trace.used == null -> "当前使用过滤后的原文"
            trace.used != trace.stage -> "当前使用${trace.used.label}"
            else -> null
        }
        if (detail != null) Text(detail, style = NoteTextStyle)
        if (trace.references.isNotEmpty()) Text("相邻参考 · " + trace.references.joinToString { it.label }, style = NoteTextStyle)
    }
    val rows = if (trace != null) listOfNotNull(trace.stage, trace.used).distinct() else
        history.current.filter { it.kind != SummaryKind.Overview }.sortedByDescending { it.covered }
    if (rows.isEmpty() && query.isEmpty()) Text("暂无阶段摘要", style = SectionTextStyle)
    for (record in rows) key(record.version) {
        val valid = record in history.valid
        val previous = history.versions.filter {
            it.kind == record.kind && it.range == record.range && it.version < record.version
        }.asReversed()
        var expanded by remember(trace != null) { mutableStateOf(trace != null) }
        Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = Spacing.Sm.size),
            verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
            Text(record.label, style = RowTextStyle, fontWeight = Title)
            if (!valid) Text("已停用，待下次压缩更新", style = NoteTextStyle)
            Text(record.text, style = SummaryTextStyle, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            if (expanded) {
                Text("第 ${record.at} 条后生效 · 版本 ${record.version}", style = NoteTextStyle)
                record.reference?.let { Text("相邻参考 · ${it.label}", style = NoteTextStyle) }
                if (record.dependencies.isNotEmpty()) Text("引用版本 " + record.dependencies.joinToString(), style = NoteTextStyle)
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            TextButton({ visit(record.start) }) { Text("回看起点") }
            if (valid) TextButton({ editing = record }, enabled = idle && !chat.busy) { Text("编辑") }
            if (trace?.hidden != true) {
                TextButton({ preview = history.plan(setOf(record.version)) }, enabled = idle) {
                    Text(if (record.kind == SummaryKind.Merge) "重建概述" else "预览重压")
                }
            }
            if (previous.isNotEmpty()) TextButton({ versions = previous }) { Text("旧版") }
        }
        HorizontalDivider()
    }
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
                Text(record.text, Modifier.padding(vertical = RowPadding), style = SummaryTextStyle)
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
