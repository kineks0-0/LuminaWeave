package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.sdk.MemoryColumn
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

private data class MemoryForm(val entry: MemoryEntry?, val schema: MemorySchema?, val directory: String)

@Composable
internal fun MemoryEntries(state: AppState, visit: (Int) -> Unit) {
    val chat = state.current
    val host = state.plugins.native
    val log = host.log(chat)
    val position = log.position(chat)
    val provider = host.provider(chat)
    var extracting by remember(chat.active, position.path) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var view by remember(chat) { mutableStateOf("") }
    var path by remember(chat) { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var form by remember(position.path) { mutableStateOf<MemoryForm?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val schema = position.schemas[view]
    val names = mapOf("" to "全部记忆", "/" to "按目录查看") + position.schemas.mapValues { it.value.label }
    val enabled = position.path.isNotEmpty() && !chat.busy && !saving
    val rows = when {
        schema != null -> position.entries.filter { it.fact.table == schema.id }
        view == "/" -> position.entries.filter { it.fact.path == path }
        else -> position.entries
    }
    fun edit(entry: MemoryEntry?) {
        error = false
        form = MemoryForm(entry, if (entry == null) schema else position.schemas[entry.fact.table], path)
    }
    fun save(change: Change) {
        saving = true
        scope.launch {
            if (log.append(position.path, listOf(change), mapped = chat.role.inventoryPath.isNotEmpty())) form = null else error = true
            saving = false
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            PanelRow(AppIcons.ListChecks, names.getValue(view)) { picking = true }
        }
        if (provider != null) TextButton({ extracting = true },
            enabled = enabled && chat.active.organizing == null && chat.active.compression?.result?.isActive != true) {
            Text("立即提取")
        }
        TextButton({ edit(null) }, enabled = enabled) { Text("新增") }
    }
    if (extracting && provider != null) ExtractionSheet(state, position, enabled) { extracting = false }
    chat.active.extractionStatus?.let { Text(it, style = NoteTextStyle) }
    if (picking) CardSheet("查看方式", { picking = false }) {
        for ((id, label) in names) PanelRow(if (id in position.schemas) AppIcons.Grid else AppIcons.ListChecks,
            label, selected = view == id) {
            view = id
            path = ""
            picking = false
        }
    }
    if (position.path.isEmpty()) {
        Text("对话开始后可添加记忆", style = SectionTextStyle)
        return
    }
    if (provider == null) Text("可在会话插件中启用长期记忆", style = NoteTextStyle)
    if (view == "/") {
        val prefix = path.takeIf { it.isNotBlank() }?.plus("/").orEmpty()
        val folders = position.entries.mapNotNull {
            it.fact.path.takeIf { name -> name.startsWith(prefix) }?.removePrefix(prefix)?.substringBefore('/')?.ifBlank { null }
        }.distinct()
        if (path.isNotEmpty()) PanelRow(AppIcons.ChevronLeft, path, showChevron = false) {
            path = path.substringBeforeLast('/', "")
        }
        for (folder in folders) PanelRow(AppIcons.Document, folder, position.directory(prefix + folder).size.toString()) {
            path = prefix + folder
        }
        if (folders.isEmpty() && rows.isEmpty()) Text("此目录暂无记忆", style = SectionTextStyle)
    } else if (rows.isEmpty()) Text(if (schema == null) "暂无长期记忆" else "暂无${schema.label}记录", style = SectionTextStyle)
    val mapped = chat.role.inventoryPath.isNotEmpty()
    if (schema != null && rows.isNotEmpty()) {
        MemoryTableRows(position, schema.visibleColumns(mapped), rows, ::edit)
    } else for (entry in rows.asReversed()) {
        val fact = entry.fact
        Column(Modifier.fillMaxWidth().clickable { edit(entry) }.padding(vertical = Spacing.Sm.size)) {
            if (fact.path.isNotBlank()) Text(fact.path, style = NoteTextStyle)
            val display = position.schemas[fact.table]?.let { table ->
                table.visibleColumns(mapped).mapNotNull { column -> fact.fields[column.id]?.let { position.label(column, it) } }
                    .joinToString(" · ")
            } ?: fact.content
            Text(display, style = RowTextStyle)
            Text(entry.origin, style = NoteTextStyle)
        }
    }
    form?.let { item ->
        MemoryEditor(item, position, mapped, enabled, error, { form = null }, ::save, visit)
    }
}

@Composable
private fun ExtractionSheet(state: AppState, position: MemoryPosition, enabled: Boolean, close: () -> Unit) {
    val chat = state.current
    val host = state.plugins.native
    val plugin = host.provider(chat) ?: return
    val model = host.outputModel(chat, plugin)
    val size = position.path.size
    val pending = remember { host.pendingExtraction(chat, position) }
    var start by remember { mutableStateOf(pending?.let { (it.first + 1).toString() }.orEmpty()) }
    var end by remember { mutableStateOf((pending?.last?.plus(1) ?: size).toString()) }
    val first = start.toIntOrNull() ?: 0
    val last = end.toIntOrNull() ?: 0
    val valid = first in 1..size && last in first..size
    CardSheet("提取长期记忆", close) {
        if (pending == null && start.isEmpty()) Text("暂无待提取消息，可指定范围重新提取", style = NoteTextStyle)
        Row(Modifier.fillMaxWidth().padding(vertical = RowPadding), horizontalArrangement = Arrangement.spacedBy(IconGap)) {
            AppTextField(start, { start = it.filter(Char::isDigit) }, Modifier.weight(1f),
                label = { Text("起始序号") }, placeholder = { Text("1–$size") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            AppTextField(end, { end = it.filter(Char::isDigit) }, Modifier.weight(1f),
                label = { Text("结束序号") }, placeholder = { Text("1–$size") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
        }
        if (!valid && start.isNotEmpty() && end.isNotEmpty()) Text("序号范围为 1–$size，起始序号不能大于结束序号", style = NoteTextStyle)
        if (valid && chat.tree.node(position.path[first - 1].id).references > 1)
            Text("写入共用位置的记忆在其他分支也可见", style = NoteTextStyle)
        if (model == null) Text("请先配置长期记忆提取模型或聊天模型", style = NoteTextStyle)
        else Text("调用 ${state.library.modelLabel(model.id) ?: model.modelId}，较长内容将分批提取", style = NoteTextStyle)
        Spacer(Modifier.height(RowPadding))
        PrimaryButton({
            close()
            state.extractMemory(first - 1 until last)
        }, Modifier.fillMaxWidth().height(ItemHeight), enabled = enabled && valid && model != null) {
            Text("开始提取")
        }
    }
}

private fun MemorySchema.visibleColumns(mapped: Boolean) = when {
    id == "event" -> columns.sortedByDescending { it.id == description }
    mapped && id == "item" -> columns.filterNot { it.id in inventoryFields }
    else -> columns
}

private fun MemoryPosition.label(column: MemoryColumn, value: String): String {
    if (column.type != "reference") return value + column.unit
    return entries.firstOrNull { it.fact.id == value }?.fact?.fields?.get("name") ?: value
}

@Composable
private fun MemoryTableRows(
    position: MemoryPosition, columns: List<MemoryColumn>, rows: List<MemoryEntry>, open: (MemoryEntry) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxOf(TouchTarget * 2, maxWidth / minOf(3, columns.size))
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Row {
                for (column in columns) Text(column.label, Modifier.width(width).padding(vertical = Spacing.Sm.size), style = SectionTextStyle)
            }
            for (entry in rows) {
                Row(Modifier.clickable { open(entry) }.heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
                    for (column in columns) {
                        val value = entry.fact.fields[column.id]?.let { position.label(column, it) } ?: "—"
                        Text(value, Modifier.width(width).padding(end = Spacing.Sm.size), style = SummaryTextStyle,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryEditor(
    form: MemoryForm, position: MemoryPosition, mapped: Boolean, enabled: Boolean, error: Boolean,
    close: () -> Unit, save: (Change) -> Unit, visit: (Int) -> Unit
) {
    val entry = form.entry
    val fact = entry?.fact
    val schema = form.schema
    var path by remember { mutableStateOf(fact?.path ?: form.directory) }
    var content by remember { mutableStateOf(fact?.content.orEmpty()) }
    val values = remember { mutableStateMapOf<String, String>().apply { putAll(fact?.fields.orEmpty()) } }
    val columns = schema?.visibleColumns(mapped).orEmpty()
    val changes = columns.mapNotNull { column ->
        val value = values[column.id]?.trim()?.ifBlank { null }
        if (value == fact?.fields?.get(column.id)) null else column.id to value
    }.toMap()
    fun invalid(column: MemoryColumn) = column.type == "number" &&
        !values[column.id].isNullOrBlank() && values[column.id]?.toDoubleOrNull()?.isFinite() != true
    val valid = if (schema == null) content.isNotBlank() else
        columns.any { !values[it.id].isNullOrBlank() } && columns.none(::invalid)
    val title = (if (fact == null) "新增" else "修改") + (schema?.label ?: "记忆")
    CardSheet(title, close) {
        if (entry != null) TextButton({ visit(entry.source?.range?.first ?: entry.recordedAt - 1) }) { Text(entry.origin) }
        if (schema == null) AppTextField(content, { content = it }, Modifier.fillMaxWidth(), label = { Text("内容") }, minLines = 2)
        for (column in columns) {
            val value = values[column.id].orEmpty()
            if (column.type == "reference") {
                var picking by remember { mutableStateOf(false) }
                PanelRow(AppIcons.Document, column.label, position.label(column, value).ifBlank { "未指定" }) { picking = true }
                if (picking) {
                    val places = position.entries.map { it.fact }.filter { it.table == "place" }
                    for (place in places) TextButton({ values[column.id] = place.id; picking = false }) {
                        Text(listOfNotNull(place.fields["name"], place.fields["area"], place.path.ifEmpty { null }).joinToString(" · "))
                    }
                    TextButton({ values.remove(column.id); picking = false }) { Text("清空") }
                }
            } else AppTextField(value, { values[column.id] = it }, Modifier.fillMaxWidth().padding(bottom = Spacing.Sm.size),
                label = { Text(column.label + column.unit.takeIf(String::isNotEmpty)?.let { " ($it)" }.orEmpty()) },
                isError = invalid(column), singleLine = column.id != schema?.description)
        }
        AppTextField(path, { path = it }, Modifier.fillMaxWidth().padding(top = Spacing.Sm.size),
            label = { Text("目录") }, placeholder = { Text("我/背包") }, singleLine = true)
        if (position.references > 1) Text("此位置由 ${position.references} 个分支共用", Modifier.padding(top = RowPadding), style = NoteTextStyle)
        if (error) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (fact != null) TextButton({ save(Change(fact.id, null)) }, enabled = enabled) { Text("遗忘") }
            Spacer(Modifier.weight(1f))
            TextButton(close) { Text("取消") }
            TextButton({
                val directory = path.trim().trim('/')
                save(Change(fact?.id, if (schema == null) content.trim() else null, directory, schema?.id, changes))
            }, enabled = enabled && valid) { Text("保存") }
        }
    }
}
