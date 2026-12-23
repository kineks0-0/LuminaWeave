package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.platform.rememberFileSaver
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImportChatButton(state: AppState, role: Role? = null, done: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ChatArchive?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    fun read(format: ChatFormat, bytes: ByteArray?) {
        scope.launch {
            if (bytes == null) error = "无法读取所选文件"
            else {
                pending = withContext(Dispatchers.Default) { readChatArchive(format, bytes) }
                if (pending == null) error = "请选择 ${format.label} 聊天记录"
            }
        }
    }
    val pickJson = rememberFilePicker(FileKind.ChatJson) { read(ChatFormat.LuminaWeave, it) }
    val pickText = rememberFilePicker(FileKind.ChatText) { read(ChatFormat.FurryBar, it) }
    IconButton({ choosing = true }) { Glyph(AppIcons.Upload, "导入聊天记录") }
    if (choosing) CardSheet("选择导入格式", { choosing = false }) {
        Row(Modifier.padding(vertical = RowPadding).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(IconGap)) {
            val button = Modifier.weight(1f).fillMaxHeight().heightIn(min = TouchTarget)
            val padding = PaddingValues(IconGap)
            PrimaryButton({ choosing = false; pickJson() }, button, contentPadding = padding) {
                Text(ChatFormat.LuminaWeave.label, textAlign = TextAlign.Center)
            }
            PrimaryButton({ choosing = false; pickText() }, button, contentPadding = padding) {
                Text(ChatFormat.FurryBar.label, textAlign = TextAlign.Center)
            }
        }
    }
    error?.let { TransferError(it) { error = null } }
    pending?.let { archive ->
        val roles = state.library.roles
        var user by remember(archive) { mutableStateOf<String?>(null) }
        var selected by remember(archive) {
            mutableStateOf(role ?: roles.firstOrNull { it.title == archive.roleName })
        }
        val create = if (archive.card == null) "新建角色" else "从附带角色卡新建"
        var name by remember(archive) { mutableStateOf(state.library.suggestName(Kind.Character, archive.roleName)) }
        val valid = selected != null || (name.isNotBlank() && state.library.suggestName(Kind.Character, name.trim()) == name.trim())
        CardSheet("导入聊天记录", { if (!state.saving) pending = null }) {
            Text("${archive.format.label} · ${archive.count} 条消息 · ${archive.branchCount} 个分支", style = NoteTextStyle)
            if (archive.senders.isNotEmpty()) MenuSetting("用户身份", user?.ifEmpty { "仅角色消息" } ?: "请选择") {
                for (sender in archive.senders) Option(sender, user == sender) { user = sender }
                if (archive.senders.size == 1) Option("仅角色消息", user == "") { user = "" }
            }
            MenuSetting("关联角色", selected?.title ?: create) {
                Option(create, selected == null) { selected = null }
                for (item in roles) Option(item.title, selected == item) { selected = item }
            }
            if (selected == null) AppTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("角色名称") }, isError = name.isNotBlank() && !valid)
            PrimaryButton({
                scope.launch {
                    val target = selected ?: run {
                        val created = (archive.card ?: CharacterDraft().role).copy(title = name.trim())
                        if (!state.saveCharacter(CharacterDraft(created), false)) {
                            error = "无法保存角色"
                            return@launch
                        }
                        created
                    }
                    state.importChat(target, archive, user)
                    pending = null
                    done()
                }
            }, Modifier.padding(top = RowPadding).fillMaxWidth().height(ActionHeight),
                enabled = valid && (archive.senders.isEmpty() || user != null) && !state.saving && !state.storageFailed) { Text("导入为新会话") }
        }
    }
}

@Composable
internal fun ExportChatDialog(state: AppState) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val saveJson = rememberFileSaver("json") { failed = true }
    val saveText = rememberFileSaver("txt") { failed = true }
    if (failed) TransferError("无法导出聊天记录") { failed = false }
    val chat = state.exportingChat ?: return
    var json by remember(chat) { mutableStateOf(true) }
    var includeCard by remember(chat) { mutableStateOf(false) }
    var exporting by remember(chat) { mutableStateOf(false) }
    CardSheet("导出聊天记录", { if (!exporting) state.exportingChat = null }) {
        val native = "LuminaWeave JSON · 全部分支"
        val plain = "TXT · 当前分支"
        MenuSetting("格式", if (json) native else plain) {
            Option(native, json) { json = true }
            Option(plain, !json) { json = false }
        }
        if (json) CheckRow("附带角色卡", includeCard) { includeCard = it }
        PrimaryButton({
            exporting = true
            val asJson = json
            val card = includeCard
            scope.launch {
                if (state.loadHistory(chat)) {
                    val content = withContext(Dispatchers.Default) {
                        if (asJson) chat.chatJson(card) else chat.chatText()
                    }
                    if (chat !== state.currentOrNull) chat.releasePages()
                    val name = chat.title.replace('/', '_').replace('\\', '_')
                    if (asJson) saveJson(name, content) else saveText(name, content)
                } else failed = true
                state.exportingChat = null
            }
        }, Modifier.fillMaxWidth().height(ActionHeight), enabled = !exporting) { Text("导出") }
    }
}

@Composable
internal fun TransferError(message: String, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, text = { Text(message) },
        confirmButton = { TextButton(close) { Text("确定") } })
}
