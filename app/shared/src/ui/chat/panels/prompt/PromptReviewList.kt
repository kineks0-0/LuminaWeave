package io.github.kineks0_0.luminaweave.ui.chat.panels.prompt

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.chat.components.request.ReadingText
import io.github.kineks0_0.luminaweave.ui.chat.components.request.SearchHit
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.PromptSourceMark
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun TokenUnit.signed(delta: Int) = (if (delta > 0) "+" else if (delta < 0) "−" else "") + format(abs(delta))

private class PreviewRow(val group: PreviewGroup, val body: PreviewBody? = null) {
    val text = if (body == null) group.title else "${body.label}\n${body.text}"
}

internal class ReviewPage(val title: String, groups: List<PreviewGroup>, val diff: Boolean = false) {
    val scroll = LazyListState()
    private val rows = groups.flatMap { group ->
        listOf(PreviewRow(group)) + group.bodies.map { PreviewRow(group, it) }
    }
    val lines = rows.map { it.text }
    private val expanded = mutableStateMapOf<PreviewGroup, Boolean>()
    private val initial = groups.firstOrNull { it.change == "修改" }
    private var located by mutableIntStateOf(-1)

    private fun open(group: PreviewGroup) = expanded[group] ?: if (diff) !group.conversation else group === initial

    fun locate(fragment: PromptFragment) {
        val row = rows.indexOfFirst { it.body?.fragment == fragment }
        if (row < 0) return
        expanded[rows[row].group] = true
        if (located == row) scroll.requestScrollToItem(visibleRows().indexOf(row))
        located = row
    }

    private fun visibleRows() = rows.indices.filter { rows[it].body == null || open(rows[it].group) }

    @Composable
    fun Content(total: Int, unit: TokenUnit, query: String, hit: SearchHit?) {
        val visible = remember { derivedStateOf { visibleRows() } }.value
        LaunchedEffect(hit, query) {
            if (hit != null) {
                located = -1
                expanded[rows[hit.row].group] = true
            }
        }
        val target = visible.indexOf(hit?.row ?: located)
        LaunchedEffect(hit, query, target) {
            if (target >= 0) scroll.requestScrollToItem(target)
        }
        if (diff && rows.isEmpty()) {
            Text("与上次一致", Modifier.padding(ChatInset), style = SectionTextStyle)
        }
        LazyColumn(Modifier.fillMaxSize(), state = scroll,
            contentPadding = PaddingValues(start = ChatInset, end = ChatInset, bottom = GroupSpacing)) {
            items(visible, key = { it }) { index ->
                val row = rows[index]
                val active = hit?.takeIf { it.row == index }?.start
                val group = row.group
                if (row.body == null) {
                    GroupHeader(group, unit, total, diff, open(group), query, active) {
                        expanded[group] = !open(group)
                        located = -1
                    }
                } else {
                    val highlight = located == index && query.isBlank()
                    PreviewParagraph(row.body, diff && !group.conversation, query, active, highlight)
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(
    group: PreviewGroup, unit: TokenUnit, total: Int, diff: Boolean, expanded: Boolean,
    query: String, active: Int?, toggle: () -> Unit
) {
    val expandable = group.bodies.isNotEmpty()
    val tap = if (expandable) Modifier.clickable(onClickLabel = if (expanded) "折叠" else "展开", onClick = toggle) else Modifier
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().then(tap).heightIn(min = ItemHeight).padding(vertical = Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            PromptSourceMark(group.source)
            ReadingText(AnnotatedString(group.title), query, active, TypeScale.Compact.copy(fontWeight = Title),
                Modifier.weight(1f, fill = false), maxLines = if (expanded) Int.MAX_VALUE else 2)
            group.change?.let {
                val color = when (it) {
                    "新增" -> AdditionInk
                    "移除" -> RemovalInk
                    else -> WarningInk
                }
                Text(it, Modifier.padding(start = Spacing.Xs.size), style = NoteTextStyle, color = color)
            }
        }
        val amount = if (diff) unit.signed(group.tokens) else unit.format(group.tokens).removeSuffix(" Token")
        Text(amount, style = TypeScale.Label)
        if (!diff) {
            val percent = (group.tokens * 100.0 / total).roundToInt()
            Text(if (percent == 0) "<1%" else "$percent%", style = NoteTextStyle)
        }
        if (expandable) DisclosureArrow(expanded) else Spacer(Modifier.width(IconSize))
    }
}

@Composable
private fun PreviewParagraph(body: PreviewBody, diff: Boolean, query: String, active: Int?, highlight: Boolean) {
    var full by remember { mutableStateOf(false) }
    val long = diff && body.text.length > 360
    val clipped = long && !full && query.isBlank()
    val add = AdditionInk
    val remove = RemovalInk
    val label = NoteTextStyle.toSpanStyle()
    val text = remember(body, clipped, add, remove, label) {
        buildAnnotatedString {
            withStyle(label) { append(body.label); append('\n') }
            body.runs.forEachIndexed { i, run ->
                val part = run.text
                when (run.change) {
                    TextChange.Same -> if (!clipped || part.length <= 128) append(part) else {
                        if (i > 0) append(part.take(64))
                        append("…")
                        if (i < body.runs.lastIndex) append(part.takeLast(64))
                    }
                    TextChange.Deleted, TextChange.Inserted -> {
                        val added = run.change == TextChange.Inserted
                        val color = if (added) add else remove
                        withStyle(SpanStyle(color = color, background = color.copy(alpha = .1f),
                            textDecoration = if (added) TextDecoration.Underline else TextDecoration.LineThrough)) {
                            append(if (clipped && part.length > 180) part.take(180) + "…" else part)
                        }
                    }
                }
            }
        }
    }
    val background = if (highlight) Modifier.background(Quiet) else Modifier
    Column(Modifier.fillMaxWidth().then(background).padding(start = NestedInset, bottom = RowPadding)) {
        SelectionContainer {
            ReadingText(text, query, active, ReadingTextStyle)
        }
        if (long && query.isBlank()) TextButton({ full = !full }) { Text(if (full) "收起整段" else "查看整段") }
    }
}
