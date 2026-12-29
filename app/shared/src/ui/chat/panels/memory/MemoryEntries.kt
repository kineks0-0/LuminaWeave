package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.MemoryView
import io.github.kineks0_0.luminaweave.app.plugins.memory.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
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
internal fun MemoryEntries(
    state: AppState, browser: MemoryBrowser, journal: MemoryJournal, trial: () -> Unit, visit: (Int) -> Unit
) {
    val chat = state.current
    val host = state.plugins.native
    val log = host.log(chat)
    val position = log.position(chat)
    val mapped = position.mapped
    val provider = host.provider(chat)
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var form by remember(chat, chat.active, position.path, position.version) { mutableStateOf<MemoryForm?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val schema = position.schemas[browser.selectedType]
    val path = browser.directory.takeIf { browser.view == MemoryView.Directory }
    val enabled = position.path.isNotEmpty() && !chat.busy && !saving && chat.active.organizing == null
    fun edit(entry: MemoryEntry?, type: MemorySchema? = schema) {
        adding = false
        error = false
        form = MemoryForm(entry, if (entry == null) type else position.schemas[entry.fact.table], path.orEmpty())
    }
    fun save(change: Change) {
        saving = true
        scope.launch {
            if (log.append(position.path, listOf(change), mapped = mapped, version = position.version,
                    expectedSequence = position.sequence)) form = null else error = true
            saving = false
        }
    }
    val empty = position.entries.isEmpty()
    val canOrganize = enabled && chat.active.compression?.result?.isActive != true
    @Composable fun update() {
        if (provider == null) {
            Text("可在会话插件中启用长期记忆", style = NoteTextStyle)
            return
        }
        if (chat.active.organizing != null) return
        val preview by produceState<List<Int>?>(null, chat, chat.active, position) {
            value = null
            snapshotFlow { host.pendingExtraction(chat, position) }
                .flowOn(Dispatchers.Default).collect { value = it }
        }
        val pending = preview
        val model = host.outputModel(chat, provider)
        when {
            pending == null -> if (empty) Text("正在统计…", style = SectionTextStyle)
            pending.isEmpty() -> if (empty) Text("暂无待整理消息", style = SectionTextStyle)
            model == null -> Text("${pending.size} 条待整理，请先配置长期记忆提取模型或聊天模型", style = SectionTextStyle)
            else -> {
                val size = position.path.size
                val options = listOf(0, 30, 10).mapNotNull { recent ->
                    val start = if (recent == 0) 0 else (size - recent).coerceAtLeast(0)
                    val count = pending.count { it >= start }
                    if (count == 0) null else MemoryRange(
                        if (recent == 0) "全部消息" else "最近 $recent 条消息", "$count 条待整理", start)
                }.distinctBy { it.detail }
                val ranges = if (empty && options.size == 1) listOf(
                    options.first().copy(detail = "可从当前会话的 ${pending.size} 条消息中整理")
                ) else options
                MemoryAction(if (empty) "整理长期记忆" else "更新", ranges, canOrganize,
                    if (empty) MemoryActionLayout.Centered else MemoryActionLayout.Inline) {
                    state.extractMemory(it until size)
                }
            }
        }
    }
    @Composable fun versions() {
        if (position.path.isNotEmpty() && (provider != null || position.sequence > 0))
            MemoryVersions(state, canOrganize, provider != null, trial.takeIf { provider === LongTermMemory }) {
                journal.changes = true
            }
    }
    val page = Modifier.fillMaxSize().padding(horizontal = PageInset)
    if (empty) {
        Column(page.verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { versions() }
            if (position.path.isEmpty()) MemoryEmpty("对话开始后可添加记忆") {}
            else MemoryEmpty("暂无长期记忆") {
                update()
                chat.active.extractionStatus?.let { Text(it, style = NoteTextStyle) }
                TextButton({ adding = true }, enabled = enabled) {
                    Glyph(AppIcons.Plus, size = IconSizes.Medium)
                    Text("手动新增", Modifier.padding(start = Spacing.Sm.size), style = TypeScale.Label)
                }
            }
        }
    } else Column(page) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            MenuTitle(browser.view.label, "切换查看方式", RowTextStyle.copy(fontWeight = Title)) {
                for (view in MemoryView.entries) Option(view.label, view == browser.view) { state.changeMemoryView(view) }
            }
            IconButton({ if (browser.selectedType == null) adding = true else edit(null) }, enabled = enabled) {
                Glyph(AppIcons.Plus, "新增记忆", size = IconSizes.Medium, tint = LocalContentColor.current)
            }
            versions()
        }
        update()
        chat.active.extractionStatus?.let { Text(it, style = NoteTextStyle) }
        MemoryList(browser, position, mapped, { edit(it) }, { journal.path = it }, visit)
    }
    if (adding) CardSheet("新增记忆", { adding = false }) {
        PanelRow(AppIcons.Document, "普通记忆") { edit(null) }
        for (table in position.schemas.values) PanelRow(AppIcons.Grid, table.label) { edit(null, table) }
    }
    form?.let { item ->
        MemoryEditor(item, position, mapped, enabled, error, { form = null }, ::save, visit)
    }
}

@Composable
private fun MemoryVersions(
    state: AppState, enabled: Boolean, canRebuild: Boolean, trial: (() -> Unit)?, changes: () -> Unit
) {
    val chat = state.current
    val branch = chat.active
    var menu by remember(branch) { mutableStateOf(false) }
    var confirmation by remember(branch, chat.inHistory) { mutableStateOf<Boolean?>(null) }
    Box {
        MoreButton("长期记忆更多操作") { menu = true }
        PopupMenu(menu, { menu = false }, overIcon = true) {
            ActionItem("变更记录") { menu = false; changes() }
            if (trial != null) ActionItem("试问一句") { menu = false; trial() }
            if (chat.inHistory) {
                ActionItem("回到最新位置", enabled = enabled) { chat.select(branch) }
            } else if (canRebuild) {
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

internal fun MemorySchema.visibleColumns(mapped: Boolean) = when {
    id == "event" -> columns.sortedByDescending { it.id == description }
    id == "item" -> columns.filterNot { mapped && it.id in inventoryFields }
        .sortedByDescending { it.id == "name" || it.id == description }
    else -> columns
}

internal fun MemoryPosition.label(column: MemoryColumn, value: String): String {
    if (column.type != "reference") return value + column.unit
    return entries.firstOrNull { it.fact.id == value }?.fact?.fields?.get("name") ?: value
}

@Composable
private fun MemoryEditor(
    form: MemoryForm, position: MemoryPosition, mapped: Boolean, canEdit: Boolean, error: Boolean,
    close: () -> Unit, save: (Change) -> Unit, visit: (Int) -> Unit
) {
    val entry = form.entry
    val fact = entry?.fact
    val schema = form.schema
    val stale = schema == null && entry != null && entry !in position.entries
    val enabled = canEdit && !stale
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
    val target = if (schema == null && !directory.isNullOrBlank())
        position.entries.firstOrNull { it.fact.uniquePath == directory } else null
    val text = content.trim().takeIf { schema == null && it != fact?.content }
    val change = if (directory == null && text == null && changes.isEmpty()) null
        else Change(fact?.id, text, directory, schema?.id, changes)
    fun invalid(column: MemoryColumn) = column.type == "number" &&
        !values[column.id].isNullOrBlank() && values[column.id]?.toDoubleOrNull()?.isFinite() != true
    val valid = if (schema == null) content.isNotBlank() else
        columns.any { !values[it.id].isNullOrBlank() } && columns.none(::invalid)
    val title = (if (fact == null) "新增" else "修改") + (schema?.label ?: "记忆")
    var preview by remember(position.sequence) { mutableStateOf(false) }
    if (preview && target != null && change != null) MemoryPreview(
        position, target.directory, target.fact.content, content.trim(), entry, restoring = false,
        enabled = enabled, close = { preview = false }, confirm = { preview = false; save(change) }
    )
    var forgetting by remember(stale) { mutableStateOf(false) }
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
        if (stale) Text("记忆已变化，请关闭后重新编辑", color = MaterialTheme.colorScheme.error)
        else if (error) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (fact != null) TextButton({ forgetting = true }, enabled = enabled) { Text("遗忘") }
            Spacer(Modifier.weight(1f))
            TextButton(close) { Text("取消") }
            TextButton({ if (target != null) preview = true else change?.let(save) }, enabled = enabled && valid && change != null) {
                Text(if (target != null) "覆盖原记忆" else "保存")
            }
        }
    }
}
