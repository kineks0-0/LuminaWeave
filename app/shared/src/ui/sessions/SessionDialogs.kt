package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun SessionDialogs(state: AppState) {
    ExportChatDialog(state)
    state.renamingChat?.let { chat ->
        var title by remember(chat.id) { mutableStateOf(chat.title) }
        val close = { state.renamingChat = null }
        AlertDialog(
            onDismissRequest = close,
            containerColor = PanelSurface,
            title = { Text("重命名会话") },
            text = { AppTextField(title, { title = it }, singleLine = true, label = { Text("会话标题") }) },
            confirmButton = {
                TextButton({ chat.rename(title); close() }, enabled = title.isNotBlank() && !state.storageFailed) {
                    Text("保存")
                }
            },
            dismissButton = { TextButton(close) { Text("取消") } }
        )
    }
    state.deletingChat?.let { chat ->
        val close = { if (!state.saving) state.deletingChat = null }
        AlertDialog(
            onDismissRequest = close,
            containerColor = PanelSurface,
            title = { Text("删除「${chat.title}」？") },
            text = {
                Text(if (state.storageFailed) "本地保存失败，未删除会话。" else "此会话的所有分支、消息和草稿都将删除，无法撤销。")
            },
            confirmButton = {
                TextButton(state::confirmDeleteChat, enabled = !state.saving && !chat.savingMessage && !state.storageFailed) {
                    Text("删除会话", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(close, enabled = !state.saving) { Text("取消") } }
        )
    }
}
