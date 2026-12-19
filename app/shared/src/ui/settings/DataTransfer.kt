package io.github.kineks0_0.luminaweave.ui.settings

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
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.platform.rememberBackupPicker
import io.github.kineks0_0.luminaweave.platform.rememberBackupSaver
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun DataTransfer(state: AppState) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val pick = rememberBackupPicker { open ->
        scope.launch {
            val source = withContext(Dispatchers.IO) { runCatching { DataBackup(open) }.getOrNull() }
            if (source == null) failed = true else {
                state.pendingBackup = source
                state.panel = Panel.DataTransfer
            }
        }
    }
    SettingsLink("导出数据") {
        state.pendingBackup = null
        state.panel = Panel.DataTransfer
    }
    SettingsLink("导入数据", click = pick)
    if (failed) AlertDialog(onDismissRequest = { failed = false },
        text = { Text("请选择 LuminaWeave 导出的 ZIP 备份") },
        confirmButton = { TextButton({ failed = false }) { Text("确定") } })
}

@Composable
internal fun DataTransferPage(state: AppState) {
    val scope = rememberCoroutineScope()
    val source = remember { state.pendingBackup }
    val options = remember { source?.options ?: state.backupOptions() }
    var selected by remember { mutableStateOf(options) }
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
            message = if (completed) "${action}完成" else "${action}失败，请检查文件和存储权限"
        }
    }
    val save = rememberBackupSaver { open ->
        transfer { withContext(Dispatchers.IO) { open().use { state.exportData(selected, it, includeKeys) } } }
    }
    DetailPage("${action}数据", ::close, actions = {
        val all = selected == options
        TextButton({ selected = if (all) emptyMap() else options }) { Text(if (all) "取消全选" else "全选") }
    }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = RowPadding)) {
            for ((group, choices) in options) {
                val checked = selected[group].orEmpty()
                val open = group in expanded
                item(group.name) {
                    BackupGroupRow(group, checked.size, choices.size, open,
                        toggle = { selected = selected.toggle(group, choices) },
                        expand = { expanded = if (open) expanded - group else expanded + group })
                }
                if (open) items(choices.entries.toList(), key = { "${group.name}:${it.key}" }) { (id, title) ->
                    Box(Modifier.padding(start = 32.dp, end = IconGap).animateItem()) {
                        CheckRow(title, id in checked) { selected = selected.toggle(group, choices, id) }
                    }
                }
            }
            item {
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
            else transfer { state.importData(source, selected) }
        }, Modifier.padding(vertical = RowPadding).fillMaxWidth().height(ActionHeight),
            enabled = selected.isNotEmpty() && !progress && !state.saving && !state.storageFailed) {
            Text(if (source == null) "导出" else "确认导入")
        }
    }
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
