package io.github.kineks0_0.luminaweave.ui.settings.storage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.backupOptions
import io.github.kineks0_0.luminaweave.app.BackupTransfer
import io.github.kineks0_0.luminaweave.app.openTransfer
import io.github.kineks0_0.luminaweave.data.local.backup.*
import io.github.kineks0_0.luminaweave.platform.rememberBackupPicker
import io.github.kineks0_0.luminaweave.platform.rememberBackupSaver
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun rememberImportBackup(state: AppState, singleChat: Boolean): () -> Unit {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val pick = rememberBackupPicker { open ->
        scope.launch {
            val source = withContext(Dispatchers.IO) {
                runCatching {
                    DataBackup(open).also { if (singleChat) it.options.checkSingleChat() }
                }.getOrNull()
            }
            if (source == null) failed = true else state.openTransfer(source, singleChat = singleChat)
        }
    }
    if (failed) AlertDialog(onDismissRequest = { failed = false },
        text = { Text(if (singleChat) "请选择单会话 ZIP 存档。整库备份请从设置中导入。" else "请选择 LuminaWeave 导出的 ZIP 备份") },
        confirmButton = { TextButton({ failed = false }) { Text("确定") } })
    return pick
}

@Composable
internal fun DataTransfer(state: AppState) {
    SettingsLink("导出数据") { state.openTransfer() }
    SettingsLink("导入数据", click = rememberImportBackup(state, singleChat = false))
}

@Composable
internal fun DataTransferPage(state: AppState) {
    val scope = rememberCoroutineScope()
    val request = remember { state.pendingBackup ?: BackupTransfer(null, state.backupOptions()) }
    val source = request.source
    val options = request.options
    val single = request.singleChat
    val importingChat = single && source != null
    var selected by remember { mutableStateOf(request.initial) }
    val selection = request.fixed + selected
    val overwrite = if (!importingChat) emptyList() else selected.flatMap { (group, choices) ->
        choices.keys.mapNotNull { id -> request.local[group]?.get(id)?.let { "${group.label}「$it」" } }
    }
    var warnOverwrite by remember { mutableStateOf(false) }
    val models = selected[BackupGroup.Models]
    var includeKeys by remember(models) { mutableStateOf(false) }
    var warnKeys by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(emptySet<BackupGroup>()) }
    var progress by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var completed by remember { mutableStateOf(false) }
    val action = if (source == null) "导出" else "导入"

    fun close() {
        if (progress) return
        state.pendingBackup = null
        state.panel = null
    }
    fun transfer(block: suspend () -> Boolean) {
        progress = true
        scope.launch {
            try {
                completed = block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                completed = false
            } finally {
                progress = false
            }
            val missing = if (completed && single && source != null) {
                source.missingLinks.map { it.label } + if (source.missingPreset) listOf("预设") else emptyList()
            } else emptyList()
            message = when {
                !completed -> "${action}失败，请检查文件和存储权限"
                missing.isNotEmpty() -> "会话已导入。缺少关联的${missing.joinToString("、")}，请在会话中重新选择。"
                else -> "${action}完成"
            }
        }
    }
    fun restore() = transfer { state.importData(requireNotNull(source), selection, single) }
    val save = rememberBackupSaver { open ->
        transfer { withContext(Dispatchers.IO) { open().use { state.exportData(selection, it, includeKeys, single) } } }
    }
    DetailPage(if (single) "${action}会话存档" else "${action}数据", ::close, actions = {
        if (!single) {
            val all = selected == options
            TextButton({ selected = if (all) emptyMap() else options }) { Text(if (all) "取消全选" else "全选") }
        }
    }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = RowPadding)) {
            if (single) item {
                val title = request.fixed.getValue(BackupGroup.Chats).values.single()
                Text(title, style = RowTextStyle)
                val role = request.fixed[BackupGroup.Characters]?.values?.singleOrNull()
                if (role != null) Text("附带角色「$role」", style = NoteTextStyle)
                if (importingChat) Text("将新增会话。未勾选覆盖的资料沿用本机版本。", style = NoteTextStyle)
                else if (BackupGroup.Books in options) Text("世界书只保留会话原有的关联，其他书可在导入后手动关联。", style = NoteTextStyle)
            }
            for ((group, choices) in options) {
                val checked = selected[group].orEmpty()
                val open = importingChat || group in expanded
                item(group.name) {
                    if (importingChat) Text(group.label, Modifier.padding(top = RowPadding), style = SectionTextStyle)
                    else BackupGroupRow(group, checked.size, choices.size, open,
                        toggle = { selected = selected.toggle(group, choices) },
                        expand = { expanded = if (open) expanded - group else expanded + group })
                }
                if (open) items(choices.entries.toList(), key = { "${group.name}:${it.key}" }) { (id, title) ->
                    val local = request.local[group]?.get(id)
                    val label = when (local) {
                        null -> title
                        title -> "覆盖本地「$title」"
                        else -> "用「$title」覆盖本地「$local」"
                    }
                    Box(Modifier.padding(start = if (importingChat) 0.dp else Spacing.Xxxl.size, end = IconGap).animateItem()) {
                        CheckRow(label, id in checked) { selected = selected.toggle(group, choices, id) }
                    }
                }
            }
            if (!single) item {
                if (BackupGroup.Chats in selected) {
                    Text(if (source == null) "会话会附带关联角色。" else "聊天记录将新增为会话，缺失的关联角色会一并导入。", style = NoteTextStyle)
                }
                if (source != null) {
                    Text("所选设置及同 ID 资料将更新。", style = NoteTextStyle)
                    if (BackupGroup.Plugins in selected) Text("已启用的插件会运行，请仅导入可信备份。", style = NoteTextStyle)
                }
            }
        }
        if (source == null && models != null) {
            CheckRow("包含 API 密钥", includeKeys) { includeKeys = it }
        }
        PrimaryButton({
            if (source == null && includeKeys) warnKeys = true
            else if (source == null) save()
            else if (state.chats.any { it.busy }) message = "请等待对话生成结束后再导入"
            else if (overwrite.isNotEmpty()) warnOverwrite = true
            else restore()
        }, Modifier.padding(vertical = RowPadding).fillMaxWidth().height(ActionHeight),
            enabled = selection.isNotEmpty() && !progress && !state.saving && !state.storageFailed) {
            Text(if (source == null) "导出" else "确认导入")
        }
    }
    if (warnOverwrite) PanelDialog(
        onDismissRequest = { warnOverwrite = false },
        title = { Text("覆盖本地资料？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                Text("其他使用这些资料的会话也会受到影响。")
                for (name in overwrite) Text(name)
            }
        },
        dismissButton = { TextButton({ warnOverwrite = false }) { Text("返回选择") } },
        confirmButton = { TextButton({ warnOverwrite = false; restore() }) {
            Text("覆盖并导入", color = MaterialTheme.colorScheme.error)
        } }
    )
    if (warnKeys) AlertDialog(
        onDismissRequest = { warnKeys = false },
        title = { Text("确认导出 API 密钥？") },
        text = { Text("所选模型的服务密钥将以明文写入 ZIP。任何拿到文件的人都可以使用这些密钥，可能产生费用。请妥善保管，勿分享备份。") },
        dismissButton = { TextButton({ warnKeys = false }) { Text("取消") } },
        confirmButton = { TextButton({ warnKeys = false; save() }) {
            Text("仍然导出", color = MaterialTheme.colorScheme.error)
        } }
    )
    if (progress) AlertDialog(onDismissRequest = {}, text = { Text("正在${action}…") }, confirmButton = {})
    message?.let { result ->
        fun dismiss() {
            message = null
            if (completed) close()
        }
        AlertDialog(onDismissRequest = ::dismiss, text = { Text(result) },
            confirmButton = { TextButton(::dismiss) { Text("确定") } })
    }
}

@Composable
private fun BackupGroupRow(
    group: BackupGroup, count: Int, total: Int, open: Boolean, toggle: () -> Unit, expand: () -> Unit
) {
    val (icon, accent) = when (group) {
        BackupGroup.Preferences -> AppIcons.Settings to Color(0xff506aba)
        BackupGroup.Chats -> AppIcons.Chat to Color(0xff168473)
        BackupGroup.Characters -> AppIcons.Sparkle to Color(0xffa74e85)
        BackupGroup.Personas -> AppIcons.User to Color(0xff7b57be)
        BackupGroup.Books -> AppIcons.Book to Color(0xff9a661b)
        BackupGroup.Presets -> AppIcons.Sliders to Color(0xff3178a3)
        BackupGroup.Models -> AppIcons.Cpu to Color(0xff4b8139)
        BackupGroup.Scripts -> AppIcons.Document to Color(0xffba5839)
        BackupGroup.Plugins -> AppIcons.Grid to Color(0xff526184)
    }
    val dark = LocalDarkTheme.current
    val angle by animateFloatAsState(if (open) 180f else 0f)
    val checked = when (count) {
        0 -> ToggleableState.Off
        total -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(GridCardRadius))
        .background(accent.copy(alpha = if (dark) .21f else .09f)), verticalAlignment = Alignment.CenterVertically) {
        TriStateCheckbox(checked, toggle, Modifier.semantics { contentDescription = group.label })
        Row(Modifier.weight(1f).clickable(onClick = expand).heightIn(min = 64.dp)
            .padding(end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).background(accent.copy(alpha = .15f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center) {
                Glyph(icon, size = 21, tint = if (dark) lerp(accent, Color.White, .55f) else accent)
            }
            Text(group.label, Modifier.weight(1f).padding(horizontal = IconGap), style = RowTextStyle)
            Text("$count/$total", style = NoteTextStyle)
            Box(Modifier.padding(start = IconGap).rotate(angle)) {
                Glyph(AppIcons.ChevronDown, if (open) "收起" else "展开", IconSizes.Medium)
            }
        }
    }
}
