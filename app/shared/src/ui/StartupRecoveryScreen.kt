package io.github.kineks0_0.luminaweave.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import io.github.kineks0_0.luminaweave.app.StartupState
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.backup.exportSnapshot
import io.github.kineks0_0.luminaweave.data.local.backup.restoreBackup
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.platform.rememberBackupPicker
import io.github.kineks0_0.luminaweave.platform.rememberBackupSaver
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*
import java.io.File
import kotlinx.coroutines.*

@Composable
internal fun StartupRecoveryScreen(
    failure: StartupState.Failed, path: String?, createStore: (String) -> ChatStore,
    scope: CoroutineScope, retry: () -> Unit, extra: (@Composable () -> Unit)?
) {
    var confirmExport by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DataBackup?>(null) }
    if (failure.restored) LaunchedEffect(failure) { retry() }

    fun runTask(error: String, block: suspend () -> Unit) {
        if (failure.busy) return
        failure.busy = true
        failure.notice = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure.notice = error
            } finally {
                failure.busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize().background(PageSurface).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = ContentMaxWidth).verticalScroll(rememberScrollState()).padding(PageInset),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
            Text("安全模式", style = PageTitleStyle, color = Ink)
            Text(failure.message, style = RowTextStyle, color = Ink)
            if (failure.busy) LinearProgressIndicator()
            failure.notice?.let { Text(it, style = NoteTextStyle) }
            Spacer(Modifier.height(Spacing.Sm.size))
            PrimaryButton(retry, enabled = !failure.busy) { Text("重新启动") }
            if (path != null) {
                val database = File(path)
                val save = rememberBackupSaver(snapshot = true) { open ->
                    runTask("导出失败，请关闭其他实例并另存为新文件") {
                        withContext(Dispatchers.IO) { database.exportSnapshot(open()) }
                        failure.notice = "已导出数据库快照"
                    }
                }
                val pick = rememberBackupPicker { open ->
                    runTask("请选择从「设置 → 导出数据」保存的 ZIP 备份") {
                        pending = withContext(Dispatchers.IO) { DataBackup(open) }
                    }
                }
                OutlinedButton({ confirmExport = true }, enabled = !failure.busy) { Text("导出数据库快照") }
                OutlinedButton(pick, enabled = !failure.busy) { Text("从备份恢复") }
                if (confirmExport) AlertDialog(
                    onDismissRequest = { confirmExport = false }, containerColor = PanelSurface,
                    title = { Text("导出数据库快照？") },
                    text = { Text("快照用于排查和修复，可能包含聊天记录和模型凭据，请妥善保管。恢复时请使用设置中导出的备份。") },
                    dismissButton = { TextButton({ confirmExport = false }) { Text("取消") } },
                    confirmButton = { TextButton({ confirmExport = false; save() }) { Text("导出") } }
                )
                pending?.let { backup ->
                    AlertDialog(
                        onDismissRequest = { pending = null }, containerColor = PanelSurface,
                        title = { Text("从备份恢复？") },
                        text = {
                            val groups = backup.options.entries.joinToString("、") { (group, items) -> "${group.label}（${items.size}）" }
                            Text("将恢复${groups}并重新启动。新库只包含备份中的数据，原库将单独保留在本机。请仅使用可信备份。")
                        },
                        dismissButton = { TextButton({ pending = null }) { Text("取消") } },
                        confirmButton = {
                            TextButton({
                                pending = null
                                runTask("恢复失败，请关闭其他实例，检查备份是否完整和本机剩余空间") {
                                    database.restoreBackup(backup, createStore)
                                    failure.restored = true
                                }
                            }) { Text("确认恢复") }
                        }
                    )
                }
            }
            Row {
                ErrorDetailsButton(failure.details)
                TextButton(copyErrorAction(failure.details) { failure.notice = "已复制错误信息" }) {
                    Text("复制错误信息")
                }
            }
            if (!failure.busy) extra?.invoke()
        }
    }
}

@Composable
internal fun ErrorDetailsButton(details: String) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("查看详情") }
    if (open) {
        var copied by remember(details) { mutableStateOf(false) }
        val copy = copyErrorAction(details) { copied = true }
        AlertDialog(
            onDismissRequest = { open = false }, containerColor = PanelSurface,
            title = { Text("错误详情") },
            text = { Text(details, Modifier.verticalScroll(rememberScrollState()), style = NoteTextStyle) },
            dismissButton = { TextButton({ open = false }) { Text("关闭") } },
            confirmButton = { TextButton(copy) { Text(if (copied) "已复制错误信息" else "复制错误信息") } }
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun copyErrorAction(details: String, onCopied: () -> Unit): () -> Unit {
    val clipboard = LocalClipboardManager.current
    return {
        clipboard.setText(AnnotatedString(details))
        onCopied()
    }
}
