package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.ui.chat.SummarySources
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*

internal data class RecompressionTarget(val record: MemorySummary, val index: Int? = null)

@Composable
internal fun RecompressionPreview(
    state: AppState, history: SummaryHistory, target: RecompressionTarget, idle: Boolean, close: () -> Unit
) {
    val chat = state.current
    var all by remember(target) { mutableStateOf(false) }
    val latest = remember(history, target, all) {
        when {
            all -> history.planAll()
            target.index != null -> target.index.takeIf { it < history.at }?.let { history.plan(it) }
            else -> history.plan(target.record)
        }
    }
    var preview by remember(target, all) { mutableStateOf(latest) }
    CardSheet("确认重压范围", close) {
        SegmentedTabs(if (all) 1 else 0, 2f) {
            SegmentTab("受影响部分", !all) { all = false }
            SegmentTab("全部已压缩内容", all) { all = true }
        }
        val plan = preview
        if (plan != latest) {
            Text("原文或摘要已变化，请重新确认范围", style = RowTextStyle)
            TextButton({ preview = latest }) { Text("刷新范围") }
        } else if (plan == null || !plan.complete) {
            Text("摘要来源不完整，无法确认重压范围", style = RowTextStyle)
        } else {
            RecompressionScope(plan, target, all)
            if (chat.memory.model == null) Text("请先配置聊天模型或记忆压缩模型", style = NoteTextStyle)
            Spacer(Modifier.height(RowPadding))
            PrimaryButton({ close(); state.recompress(plan) }, Modifier.fillMaxWidth().height(ItemHeight),
                enabled = idle && !chat.busy && !chat.inHistory && chat.memory.model != null) { Text("确认重压") }
        }
        TextButton(close, Modifier.fillMaxWidth()) { Text("取消") }
    }
}

@Composable
private fun RecompressionScope(plan: RecompressionPlan, target: RecompressionTarget, all: Boolean) {
    val reused = plan.steps.flatMap { it.inputs }.mapTo(mutableSetOf()) { it.version }
    if (all) Text("从原文重新整理，可能需要多次调用模型。", style = NoteTextStyle)
    for (step in plan.steps) {
        val record = step.record
        val title = if (record.kind == SummaryKind.Merge) "重建 · ${record.label}" else "重读 · ${MemorySource(step.read).label}"
        Text(title, Modifier.padding(top = RowPadding), style = RowTextStyle, fontWeight = Title)
        val changes = step.inputs.filter { it.version in plan.versions }
        val reason = when {
            all -> null
            changes.isNotEmpty() -> "引用了" + changes.joinToString("、") {
                val kind = if (it.kind == SummaryKind.Merge) "概述" else "摘要"
                "${MemorySource(it.range).label}的$kind"
            }
            target.index != null && step.reference?.contains(target.index) == true -> "参考了修改过的第 ${target.index + 1} 条消息"
            record.kind == SummaryKind.Merge -> "沿用已有阶段摘要，不重读原文"
            record.kind != target.record.kind || record.range != target.record.range -> "所选摘要依赖这一段，需先更新"
            target.index != null -> "第 ${target.index + 1} 条所在阶段"
            else -> null
        }
        if (reason != null) Text(reason, style = NoteTextStyle)
        step.reference?.let { Text("相邻参考 · ${MemorySource(it).label}", style = NoteTextStyle) }
    }
    HorizontalDivider(Modifier.padding(vertical = RowPadding))
    for (record in plan.retained) {
        val verb = if (record.version in reused) "沿用" else "保留"
        Text("$verb · ${record.label}", style = SectionTextStyle)
    }
    for (range in plan.retainedRanges) Text("原文保留 · ${MemorySource(range).label}", style = SectionTextStyle)
    if (plan.steps.any { it.record.manual }) {
        Text("手动补充的内容可能丢失，完成后可查看旧版。", Modifier.padding(top = RowPadding), style = NoteTextStyle)
    }
}

internal val RecompressionStatus.Running.label: String get() {
    val action = if (step.record.kind == SummaryKind.Merge) "正在重建${step.record.label}"
        else "正在重读${MemorySource(step.read).label}"
    return "$number/$total · $action"
}

@Composable
internal fun RecompressionResult(history: SummaryHistory, status: RecompressionStatus) {
    val branch = history.branch
    var previous by remember(status) { mutableStateOf(false) }
    val text = when (status) {
        is RecompressionStatus.Running -> return
        is RecompressionStatus.Done -> "已更新 ${status.updated.size} 份摘要"
        is RecompressionStatus.Failed -> "重压失败，原摘要未变。${status.reason}"
        RecompressionStatus.Cancelled -> "已取消重压，原摘要未变"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = PageInset), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = SectionTextStyle)
        if (status is RecompressionStatus.Done) {
            TextButton({ previous = true }) { Text("查看旧版") }
            if (previous) SummaryVersions(history, status.previous) { previous = false }
        }
        IconButton({ branch.recompression = null; branch.memoryError = null }) { Glyph(AppIcons.Close, "关闭重压结果") }
    }
}

@Composable
internal fun SummaryVersions(
    history: SummaryHistory, records: List<MemorySummary>, index: Int? = null, close: () -> Unit
) {
    var source by remember(records) { mutableStateOf<MemorySummary?>(null) }
    val selected = source
    if (selected != null) {
        SummarySources(history, selected, index) { source = null }
        return
    }
    CardSheet("旧版摘要", close) {
        for (record in records) {
            Text(record.label, style = RowTextStyle, fontWeight = Title)
            Text("版本 ${record.version} · 第 ${record.at} 条后", style = NoteTextStyle)
            SelectionContainer { Text(record.text, Modifier.padding(top = RowPadding), style = SummaryTextStyle) }
            TextButton({ source = record }) { Text("查看来源") }
        }
    }
}
