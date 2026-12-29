package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryEntry
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.ui.chat.components.SourceMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.SummarySources
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

private const val OriginalPageSize = 10

@Composable
internal fun PlaceEvents(history: SummaryHistory, events: List<MemoryEntry>, visit: (Int) -> Unit) {
    if (events.isEmpty()) Text("这里还没有记录过事件", style = SectionTextStyle)
    for ((index, entry) in events.withIndex()) key(history.branch, entry.fact.id) {
        if (index > 0) HorizontalDivider()
        val fields = entry.fact.fields
        val details = listOfNotNull(fields["time"], fields["people"]).joinToString(" · ")
        val sources = entry.eventSources
        val first = sources.firstOrNull()
        val origin = when {
            first == null -> entry.recordedLabel
            sources.size == 1 && first.range.first == first.range.last -> "来源 · ${first.label}"
            else -> "提取范围 · " + sources.joinToString("、") { it.label }
        }
        var expanded by remember(entry) { mutableStateOf(false) }
        val toggle = if (sources.isEmpty()) Modifier else Modifier.clickable(
            role = Role.Button, onClickLabel = if (expanded) "收起原文" else "展开原文"
        ) { expanded = !expanded }
        Row(Modifier.fillMaxWidth().then(toggle).heightIn(min = TouchTarget).padding(vertical = RowPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                fields["summary"]?.let { Text(it, style = RowTextStyle, fontWeight = Title) }
                if (details.isNotBlank()) Text(details, style = NoteTextStyle)
                Text(origin, style = NoteTextStyle)
            }
            if (sources.isNotEmpty()) MenuArrow(expanded, size = IconSizes.Small)
        }
        Expandable(expanded) { EventOriginals(history, sources, visit) }
    }
}

@Composable
private fun EventOriginals(history: SummaryHistory, sources: List<MemorySource>, visit: (Int) -> Unit) {
    val originals = remember(sources) {
        buildMap {
            for (source in sources) for (index in source.range) {
                if (source.filtered[index]?.isBlank() != true) put(index, source)
            }
        }
    }
    var shown by remember(sources) { mutableIntStateOf(OriginalPageSize) }
    for ((index, source) in originals.entries.take(shown)) {
        SourceMessage(history, index, source, Modifier.padding(vertical = Spacing.Sm.size))
    }
    if (shown < originals.size) TextButton({ shown += OriginalPageSize }) {
        Text("继续查看原文（剩余 ${originals.size - shown} 条）")
    }
    var summary by remember { mutableStateOf<MemorySummary?>(null) }
    FlowRow(Modifier.fillMaxWidth()) {
        originals.keys.firstOrNull()?.let { start -> TextButton({ visit(start) }) { Text("回看起点") } }
        for (record in history.current) {
            val range = history.originals(record) ?: continue
            if (originals.keys.any { it in range && record.source?.filtered?.get(it)?.isBlank() != true }) {
                TextButton({ summary = record }) { Text(record.label) }
            }
        }
    }
    summary?.let { SummarySources(history, it) { summary = null } }
}
