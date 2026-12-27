package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.sdk.MemoryColumn
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

private data class MemoryForm(val entry: MemoryEntry?, val schema: MemorySchema?, val directory: String)

@Composable
internal fun MemoryEntries(state: AppState, visit: (Int) -> Unit) {
    val chat = state.current
    val host = state.plugins.native
    val log = host.log(chat)
    val position = log.position(chat)
    val mapped = chat.role.inventoryPath.isNotEmpty()
    val provider = host.provider(chat)
    val scope = rememberCoroutineScope()
    var view by remember(chat, position.version) { mutableStateOf("") }
    var path by remember(chat, position.version) { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var form by remember(chat, chat.active, position.path, position.version) { mutableStateOf<MemoryForm?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val schema = position.schemas[view]
    val names = mapOf("" to "全部记忆", "/" to "按目录查看") + position.schemas.mapValues { it.value.label }
    val enabled = position.path.isNotEmpty() && !chat.busy && !saving && chat.active.organizing == null
    fun edit(entry: MemoryEntry?, type: MemorySchema? = schema) {
        adding = false
        error = false
        form = MemoryForm(entry, if (entry == null) type else position.schemas[entry.fact.table], path.orEmpty())
    }
    fun save(change: Change) {
        saving = true
        scope.launch {
            if (log.append(position.path, listOf(change), mapped = mapped, version = position.version)) form = null else error = true
            saving = false
        }
    }
    if (provider != null && position.path.isNotEmpty() && chat.active.organizing == null) {
        val preview by produceState<List<Int>?>(null, chat, chat.active, position) {
            value = null
            snapshotFlow { host.pendingExtraction(chat, position) }
                .flowOn(Dispatchers.Default).collect { value = it }
        }
        val pending = preview
        val model = host.outputModel(chat, provider)
        when {
            pending == null -> Text("正在统计…", style = SectionTextStyle)
            pending.isEmpty() -> Text("暂无待整理消息", style = SectionTextStyle)
            model == null -> Text("${pending.size} 条待整理，请先配置长期记忆提取模型或聊天模型", style = SectionTextStyle)
            else -> {
                val size = position.path.size
                val options = listOf(0, 30, 10).mapNotNull { recent ->
                    val start = if (recent == 0) 0 else (size - recent).coerceAtLeast(0)
                    val count = pending.count { it >= start }
                    if (count == 0) null else MemoryRange(
                        if (recent == 0) "全部消息" else "最近 $recent 条消息", "$count 条待整理", start)
                }.distinctBy { it.detail }
                MemoryAction("更新长期记忆", options, enabled && chat.active.compression?.result?.isActive != true) {
                    state.extractMemory(it until size)
                }
            }
        }
    }
    chat.active.extractionStatus?.let { Text(it, style = NoteTextStyle) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            PanelRow(AppIcons.ListChecks, names.getValue(view)) { picking = true }
        }
        TextButton({ if (schema == null) adding = true else edit(null) }, enabled = enabled) { Text("新增") }
        if (provider != null && position.path.isNotEmpty()) {
            MemoryVersions(state, enabled && chat.active.compression?.result?.isActive != true)
        }
    }
    if (adding) CardSheet("新增记忆", { adding = false }) {
        PanelRow(AppIcons.Document, "普通记忆") { edit(null) }
        for (table in position.schemas.values) PanelRow(AppIcons.Grid, table.label) { edit(null, table) }
    }
    if (picking) CardSheet("查看方式", { picking = false }) {
        for ((id, label) in names) PanelRow(if (id in position.schemas) AppIcons.Grid else AppIcons.ListChecks,
            label, selected = view == id) {
            view = id
            path = null
            picking = false
        }
    }
    if (position.path.isEmpty()) {
        Text("对话开始后可添加记忆", style = SectionTextStyle)
        return
    }
    if (provider == null) Text("可在会话插件中启用长期记忆", style = NoteTextStyle)
    @Composable fun entryRow(entry: MemoryEntry, label: String) {
        val fact = entry.fact
        Column(Modifier.fillMaxWidth().clickable { edit(entry) }.heightIn(min = TouchTarget).padding(vertical = Spacing.Sm.size)) {
            if (label.isNotBlank() && label != fact.fields["name"]) Text(label, style = NoteTextStyle)
            val display = position.schemas[fact.table]?.let { table ->
                table.visibleColumns(mapped).mapNotNull { column -> fact.fields[column.id]?.let { position.label(column, it) } }
                    .joinToString(" · ")
            } ?: fact.content
            Text(display, style = RowTextStyle)
            Text(entry.origin, style = NoteTextStyle)
        }
    }
    when {
        schema != null -> key(schema.id) {
            val rows = position.entries.filter { it.fact.table == schema.id }
            if (rows.isEmpty()) Text("暂无${schema.label}记录", style = SectionTextStyle)
            else MemoryTableRows(position, schema.visibleColumns(mapped), rows) { edit(it) }
        }
        view == "/" -> MemoryDirectory(position, path, { path = it }) { entry, name -> entryRow(entry, name) }
        position.entries.isEmpty() -> Text("暂无长期记忆", style = SectionTextStyle)
        else -> for (entry in position.entries.asReversed()) entryRow(entry, entry.directory)
    }
    form?.let { item ->
        MemoryEditor(item, position, mapped, enabled, error, { form = null }, ::save, visit)
    }
}

@Composable
private fun MemoryDirectory(
    position: MemoryPosition, path: String?, navigate: (String?) -> Unit, row: @Composable (MemoryEntry, String) -> Unit
) {
    // null 是目录首页，空路径只收纳未分类的记录。
    if (path != null) PanelRow(AppIcons.ChevronLeft, path.ifEmpty { "未分类" }, showChevron = false) {
        navigate(path.substringBeforeLast('/', "").ifEmpty { null })
    }
    val entries = if (path == null) position.entries else position.directory(path)
    if (entries.isEmpty()) Text("此目录暂无记忆", style = SectionTextStyle)
    val (here, children) = entries.partition { it.directory == path }
    for (entry in here.asReversed()) row(entry, "")
    val prefix = path?.let { "$it/" }.orEmpty()
    for ((name, group) in children.groupBy { it.directory.removePrefix(prefix).substringBefore('/') }) {
        val next = prefix + name
        if (path == null || group.any { it.directory != next }) {
            PanelRow(AppIcons.Document, name.ifEmpty { "未分类" }, group.size.toString()) { navigate(next) }
        } else for (entry in group.asReversed()) row(entry, name)
    }
}

@Composable
private fun MemoryVersions(state: AppState, enabled: Boolean) {
    val chat = state.current
    val branch = chat.active
    var menu by remember(branch) { mutableStateOf(false) }
    var confirmation by remember(branch, chat.inHistory) { mutableStateOf<Boolean?>(null) }
    Box {
        MoreButton("长期记忆更多操作") { menu = true }
        PopupMenu(menu, { menu = false }, overIcon = true) {
            if (chat.inHistory) {
                ActionItem("回到最新位置", enabled = enabled) { chat.select(branch) }
            } else {
                ActionItem("重建长期记忆", enabled = enabled) { confirmation = true }
                if (branch.previousMemoryVersion != null) {
                    ActionItem("恢复上一版", enabled = enabled) { confirmation = false }
                }
            }
        }
    }
    val rebuild = confirmation ?: return
    val close = { confirmation = null }
    PanelDialog(
        onDismissRequest = close,
        title = { Text(if (rebuild) "重建长期记忆？" else "恢复上一版长期记忆？") },
        text = {
            Text(if (rebuild) "将从当前分支的全部聊天原文重新整理。手动修改不会保留，已遗忘的内容可能重新出现。完成后可恢复上一版。"
                else "当前分支的长期记忆和整理进度将回到重建前，重建后的记忆修改会丢失。聊天原文不变。")
        },
        dismissButton = { TextButton(close) { Text("取消") } },
        confirmButton = {
            TextButton({
                close()
                if (rebuild) state.rebuildMemory() else state.restoreMemory()
            }, enabled = enabled) { Text(if (rebuild) "确认重建" else "确认恢复") }
        }
    )
}

private fun MemorySchema.visibleColumns(mapped: Boolean) = when {
    id == "event" -> columns.sortedByDescending { it.id == description }
    id == "item" -> columns.filterNot { mapped && it.id in inventoryFields }
        .sortedByDescending { it.id == "name" || it.id == description }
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
        val viewport = maxWidth
        val visible = (viewport / (TouchTarget * 2)).toInt().coerceAtLeast(3)
        val width = viewport / minOf(visible, columns.size)
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Row {
                for (column in columns) Text(column.label, Modifier.width(width).padding(vertical = Spacing.Sm.size), style = SectionTextStyle)
            }
            for (entry in rows) {
                Column(Modifier.clickable { open(entry) }.heightIn(min = TouchTarget).padding(vertical = Spacing.Xs.size),
                    verticalArrangement = Arrangement.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        for (column in columns) {
                            val value = entry.fact.fields[column.id]?.let { position.label(column, it) } ?: "—"
                            Text(value, Modifier.width(width).padding(end = Spacing.Sm.size), style = SummaryTextStyle,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (entry.directory.isNotEmpty()) Text(entry.directory, Modifier.widthIn(max = viewport),
                        style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    var path by remember { mutableStateOf(entry?.directory ?: form.directory) }
    var content by remember { mutableStateOf(fact?.content.orEmpty()) }
    val values = remember { mutableStateMapOf<String, String>().apply { putAll(fact?.fields.orEmpty()) } }
    val columns = schema?.visibleColumns(mapped).orEmpty()
    val changes = columns.mapNotNull { column ->
        val value = values[column.id]?.trim()?.ifBlank { null }
        if (value == fact?.fields?.get(column.id)) null else column.id to value
    }.toMap()
    // 后续只改说明时，仍要继承用户在更早位置修正的目录，反之亦然。
    val directory = path.trim().trim('/').takeIf { it != entry?.directory }
    val text = content.trim().takeIf { schema == null && it != fact?.content }
    val change = if (directory == null && text == null && changes.isEmpty()) null
        else Change(fact?.id, text, directory, schema?.id, changes)
    fun invalid(column: MemoryColumn) = column.type == "number" &&
        !values[column.id].isNullOrBlank() && values[column.id]?.toDoubleOrNull()?.isFinite() != true
    val valid = if (schema == null) content.isNotBlank() else
        columns.any { !values[it.id].isNullOrBlank() } && columns.none(::invalid)
    val title = (if (fact == null) "新增" else "修改") + (schema?.label ?: "记忆")
    var forgetting by remember { mutableStateOf(false) }
    if (forgetting && fact != null) PanelDialog(
        onDismissRequest = { forgetting = false },
        title = { Text("遗忘这条记忆？") },
        text = {
            val scope = if (position.references > 1) "${position.references} 个分支" else "当前分支"
            Text("从第 ${position.path.size} 条消息起，${scope}将不再保留这条记忆。")
        },
        dismissButton = { TextButton({ forgetting = false }) { Text("取消") } },
        confirmButton = {
            TextButton({ forgetting = false; save(Change(fact.id, null)) }, enabled = enabled) { Text("确认遗忘") }
        }
    )
    SheetDetail(title, close) {
        if (entry != null) TextButton({ visit(entry.source?.range?.first ?: entry.recordedAt - 1) }) { Text(entry.origin) }
        if (schema == null) AppTextField(content, { content = it }, Modifier.fillMaxWidth(), label = { Text("内容") }, minLines = 2)
        for (column in columns) {
            val value = values[column.id].orEmpty()
            if (column.type == "reference") {
                var picking by remember { mutableStateOf(false) }
                PanelRow(AppIcons.Document, column.label, position.label(column, value).ifBlank { "未指定" }) { picking = true }
                if (picking) CardSheet(column.label, { picking = false }) {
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
            if (fact != null) TextButton({ forgetting = true }, enabled = enabled) { Text("遗忘") }
            Spacer(Modifier.weight(1f))
            TextButton(close) { Text("取消") }
            TextButton({ change?.let(save) }, enabled = enabled && valid && change != null) { Text("保存") }
        }
    }
}
