package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.MemoryView
import io.github.kineks0_0.luminaweave.app.plugins.memory.*
import io.github.kineks0_0.luminaweave.sdk.MemoryColumn
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

internal class MemoryBrowser(private val state: AppState) {
    val view get() = state.memoryView
    var filter by mutableStateOf<String?>(null)
    var category by mutableStateOf<String?>(null)
    var directory by mutableStateOf<String?>(null)
    val selectedType get() = when (view) {
        MemoryView.Reading -> filter
        MemoryView.Archive -> category
        MemoryView.Directory -> null
    }
    val scrolls = MemoryView.entries.associateWith { LazyListState() }
    val expanded = MemoryView.entries.associateWith { mutableStateSetOf<String>() }

    val levelTitle get() = when (view) {
        MemoryView.Reading -> null
        MemoryView.Archive -> category?.let { types.getValue(it) }
        MemoryView.Directory -> directory?.ifEmpty { "未分类" }
    }

    fun goUp() {
        when (view) {
            MemoryView.Reading -> return
            MemoryView.Archive -> category = null
            MemoryView.Directory -> directory = directory?.substringBeforeLast('/', "")?.ifEmpty { null }
        }
        scrolls.getValue(view).requestScrollToItem(0)
    }
}

private val types = linkedMapOf("event" to "事件", "place" to "场所", "item" to "物品", "" to "其他")

@Composable
internal fun MemoryList(
    browser: MemoryBrowser, position: MemoryPosition, mapped: Boolean,
    edit: (MemoryEntry) -> Unit, versions: (String) -> Unit, visit: (Int) -> Unit
) {
    val view = browser.view
    val scroll = browser.scrolls.getValue(view)
    val expanded = browser.expanded.getValue(view)
    val type = browser.selectedType
    val entries = position.entries.asReversed()
    val table = position.schemas[type].takeIf { view == MemoryView.Archive }
    val columns = when (table?.id) {
        "item" -> if (mapped) listOf("name", "description") else listOf("name", "owner", "quantity")
        "event" -> listOf("time", "summary")
        "place" -> listOf("name", "area")
        else -> emptyList()
    }.mapNotNull { id -> table?.columns?.find { it.id == id } }
    fun LazyListScope.records(rows: List<MemoryEntry>, label: String = "") {
        items(rows, key = { it.fact.id }) { entry ->
            val id = entry.fact.id
            val open = id in expanded
            MemoryRecordRow(position, entry, label, columns, mapped, open,
                toggle = { if (open) expanded.remove(id) else expanded.add(id) },
                edit = { edit(entry) }, versions = versions, visit = { visit(entry.source?.range?.first ?: entry.recordedAt - 1) })
        }
    }
    if (view == MemoryView.Reading) {
        val filters = listOf(null) + types.keys
        Row(Modifier.fillMaxWidth().heightIn(min = TouchTarget).selectableGroup()
            .selectionPill(filters.indexOf(type), filters.size.toFloat(),
                if (LocalStyles.current.selected) SelectionColor else Quiet, maxSize = DpSize(52.dp, 32.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            for (id in filters) SegmentTab(types[id] ?: "全部", id == type) {
                browser.filter = id
                scroll.requestScrollToItem(0)
            }
        }
    }
    browser.levelTitle?.let { title ->
        PanelRow(AppIcons.ChevronLeft, title, showChevron = false, click = browser::goUp)
    }
    LazyColumn(Modifier.fillMaxWidth(), state = scroll, contentPadding = PaddingValues(bottom = PageInset)) {
        when {
            view == MemoryView.Directory -> {
                val path = browser.directory
                val rows = if (path == null) entries else position.directory(path).asReversed()
                if (rows.isEmpty()) item { Text("此目录暂无记忆", style = SectionTextStyle) }
                val (here, children) = rows.partition { it.directory == path }
                records(here)
                val prefix = path?.let { "$it/" }.orEmpty()
                for ((name, group) in children.groupBy { it.directory.removePrefix(prefix).substringBefore('/') }) {
                    val next = prefix + name
                    if (path == null || group.any { it.directory != next }) {
                        item {
                            PanelRow(AppIcons.Folder, name.ifEmpty { "未分类" }, group.size.toString()) {
                                browser.directory = next
                                scroll.requestScrollToItem(0)
                            }
                            HorizontalDivider()
                        }
                    } else records(group, name)
                }
            }
            view == MemoryView.Archive && type == null -> {
                val counts = entries.groupingBy { it.fact.table.orEmpty() }.eachCount()
                for ((id, label) in types) item {
                    PanelRow(null, label, (counts[id] ?: 0).toString()) {
                        browser.category = id
                        scroll.requestScrollToItem(0)
                    }
                    HorizontalDivider()
                }
                item { Text("最近更新", Modifier.padding(top = Spacing.Lg.size), style = NoteTextStyle) }
                records(entries.sortedByDescending { it.recordedAt }.take(3))
            }
            else -> {
                val rows = if (type == null) entries else entries.filter { it.fact.table.orEmpty() == type }
                if (rows.isEmpty()) item { Text("暂无${types[type]}记录", style = SectionTextStyle) }
                else if (columns.isNotEmpty()) item {
                    MemoryCells(columns, null, false) { it.label }
                }
                records(rows)
            }
        }
    }
}

private fun Modifier.expandMemory(expanded: Boolean, toggle: () -> Unit) =
    clickable(onClick = toggle).heightIn(min = TouchTarget).semantics {
        stateDescription = if (expanded) "已展开" else "已收起"
    }

@Composable
private fun MemoryCells(columns: List<MemoryColumn>, toggle: (() -> Unit)?, expanded: Boolean, text: (MemoryColumn) -> String) {
    val header = toggle == null
    val modifier = if (toggle == null) Modifier.background(Quiet, RoundedCornerShape(Radius.Xs))
        else Modifier.expandMemory(expanded, toggle)
    Row(modifier.fillMaxWidth().padding(Spacing.Sm.size), horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically) {
        for (column in columns) {
            val weight = when (column.id) {
                "quantity" -> .55f
                "summary", "description" -> 2f
                else -> 1f
            }
            Text(text(column), Modifier.weight(weight), style = if (header) NoteTextStyle else SummaryTextStyle,
                maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        }
        if (header) Spacer(Modifier.size(IconSizes.Small.dp)) else MenuArrow(expanded, size = IconSizes.Small)
    }
}

@Composable
private fun MemoryRecordRow(
    position: MemoryPosition, entry: MemoryEntry, label: String, columns: List<MemoryColumn>,
    mapped: Boolean, expanded: Boolean, toggle: () -> Unit, edit: () -> Unit, versions: (String) -> Unit, visit: () -> Unit
) {
    val fact = entry.fact
    val schema = position.schemas[fact.table]
    fun value(column: MemoryColumn) = fact.fields[column.id]?.let { position.label(column, it) }
    val fields = schema?.visibleColumns(mapped).orEmpty()
    val titleFields = if (fact.table == "event") listOf("time", "place") else listOf("name")
    // 长正文展开后使用整行宽度，避免在表格单元格内逐字换行。
    val useCells = columns.any { it.id in fact.fields } && !(expanded && columns.any { it.id == schema?.description })
    Column(Modifier.fillMaxWidth()) {
        if (useCells) {
            MemoryCells(columns, toggle, expanded) { value(it) ?: "—" }
        } else {
            val title = titleFields.mapNotNull { id -> fields.find { it.id == id }?.let(::value) }.joinToString(" · ")
            val body = if (schema == null) fact.content else fact.fields[schema.description].orEmpty()
            val lines = if (expanded) Int.MAX_VALUE else 2
            Column(Modifier.fillMaxWidth().expandMemory(expanded, toggle)
                .padding(vertical = Spacing.Md.size + Spacing.Xxs.size), verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                if (label.isNotBlank() && label != title) Text(label, style = NoteTextStyle)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    if (title.isNotEmpty()) Text(title, Modifier.weight(1f), style = SummaryTextStyle,
                        fontWeight = Title, maxLines = lines, overflow = TextOverflow.Ellipsis)
                    else Text(body.ifBlank { fact.content }, Modifier.weight(1f), style = SummaryTextStyle,
                        maxLines = lines, overflow = TextOverflow.Ellipsis)
                    if (columns.isEmpty()) Text(types.getValue(fact.table.orEmpty()), style = NoteTextStyle)
                    MenuArrow(expanded, size = IconSizes.Small)
                }
                if (title.isNotEmpty() && body.isNotEmpty())
                    Text(body, style = SummaryTextStyle, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
        }
        if (expanded) {
            val details = fields.filterNot {
                if (useCells) it in columns else it.id in titleFields || it.id == schema?.description
            }.mapNotNull { field ->
                val content = value(field) ?: if (columns.isNotEmpty() && field.id.startsWith("x_")) "—" else null
                content?.let { field.label to it }
            }
            val path = fact.uniquePath
            val panel = Modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(PanelRadius))
            if (path != null) {
                Row(panel.padding(start = Spacing.Md.size), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
                    Text("目录", style = NoteTextStyle)
                    Text(path, Modifier.weight(1f).padding(vertical = Spacing.Sm.size), style = TypeScale.Caption)
                    TextButton({ versions(path) }) { Text("历史版本") }
                }
            } else if (details.isNotEmpty() || entry.directory.isNotEmpty()) {
                Column(panel.padding(Spacing.Md.size),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    for ((name, content) in details) MemoryField(name, content)
                    if (entry.directory.isNotEmpty()) MemoryField("目录", entry.directory)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    MemorySourceButton(entry.origin, visit)
                }
                TextButton(edit) {
                    Glyph(AppIcons.Edit, size = IconSizes.Small)
                    Text("编辑", Modifier.padding(start = Spacing.Xs.size))
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
internal fun MemorySourceButton(label: String, visit: () -> Unit) {
    TextButton(visit) {
        Text(label, Modifier.weight(1f, fill = false), style = NoteTextStyle)
        Box(Modifier.padding(start = Spacing.Xs.size).rotate(45f)) {
            Glyph(AppIcons.Send, "跳到聊天", size = IconSizes.Small, tint = Muted)
        }
    }
}

@Composable
private fun MemoryField(label: String, content: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
        Text(label, Modifier.weight(1f), style = NoteTextStyle)
        Text(content, Modifier.weight(2f), style = TypeScale.Caption)
    }
}
