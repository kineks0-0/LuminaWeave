package io.github.kineks0_0.luminaweave.ui.chat.components.composer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatSheetHandle
import io.github.kineks0_0.luminaweave.ui.chat.panels.rememberSheetExpansion
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.render.ChatHint
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageEditor(chat: Conversation, message: ChatMessage, inline: Boolean, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val count = chat.tree.node(message.id).references
    val value = remember { TextFieldState(message.text) }
    var failed by remember { mutableStateOf(false) }
    var affected by remember(message) { mutableIntStateOf(0) }
    fun save(updateMemory: Boolean) {
        affected = 0
        scope.launch {
            if (chat.editMessage(message, value.text.toString(), updateMemory)) close() else failed = true
        }
    }
    val submit: () -> Unit = {
        if (!value.text.contentEquals(message.text)) affected = chat.affectedMemories(message)
        if (affected == 0) save(false)
    }
    if (affected > 0) {
        PanelDialog(
            onDismissRequest = { affected = 0 },
            title = { Text("更新记忆？") },
            text = {
                Text(if (affected == 1) "这条消息已经总结过了，是否同步更新记忆？"
                    else "这条消息已被总结到 $affected 个分支的记忆中，是否一起更新？")
            },
            dismissButton = { TextButton({ save(false) }) { Text("仅保存消息") } },
            confirmButton = { TextButton({ save(true) }) { Text("保存并更新记忆") } }
        )
    }
    val warning = @Composable {
        if (count > 1) ChatHint(enabled = inline) {
            Text("修改会同步到 ${count} 个分支", color = Muted, fontSize = HintTextSize)
        }
    }
    val canSave = !chat.busy && value.text.isNotBlank()
    if (inline) {
        val focus = remember { FocusRequester() }
        BasicTextField(
            value,
            Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "消息正文" }
                .inputBackground().padding(16.dp),
            cursorBrush = SolidColor(Ink), textStyle = UserMessageStyle.copy(color = Ink),
            lineLimits = TextFieldLineLimits.MultiLine(2, 5)
        )
        LaunchedEffect(Unit) { focus.requestFocus() }
        if (failed) ChatHint { Text("保存失败，请重试", color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { warning() }
            TextButton(close, enabled = !chat.savingMessage) { Text("取消") }
            PrimaryButton(submit, enabled = canSave) { Text("完成") }
        }
        return
    }

    var confirmDiscard by remember { mutableStateOf(false) }
    val canClose = remember(message) {
        {
            if (!chat.savingMessage && !value.text.contentEquals(message.text)) confirmDiscard = true
            !chat.savingMessage && value.text.contentEquals(message.text)
        }
    }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)) {
        it != SheetValue.Hidden || canClose()
    }
    val cancel = { if (canClose()) close() }
    EditorSheet(sheet, value, cancel, saving = chat.savingMessage, header = {
        TextButton(cancel, enabled = !chat.savingMessage) { Text("取消") }
        Text("编辑消息", style = SheetTitleStyle)
        PrimaryButton(submit, enabled = canSave) { Text("完成") }
    }) {
        warning()
        if (failed) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
    }
    if (confirmDiscard) {
        PanelDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃修改？") },
            dismissButton = { TextButton({ confirmDiscard = false }) { Text("继续编辑") } },
            confirmButton = { TextButton(close) { Text("放弃修改") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorSheet(
    sheet: SheetState,
    value: TextFieldState,
    close: () -> Unit,
    inputTransformation: InputTransformation? = null,
    saving: Boolean = false,
    header: @Composable RowScope.() -> Unit,
    notice: @Composable () -> Unit = {}
) {
    val expansion = rememberSheetExpansion(sheet)
    val focus = remember { FocusRequester() }
    PanelSheet(
        onDismissRequest = close,
        sheetState = sheet,
        scrimColor = OverlayScrim,
        dragHandle = { ChatSheetHandle(expansion) }
    ) {
        Column(Modifier.fillMaxWidth().height(expansion.contentHeight()).padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically, content = header)
            notice()
            BasicTextField(
                value,
                Modifier.padding(vertical = 10.dp).weight(1f).fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = "消息正文" }.inputBackground().padding(16.dp),
                inputTransformation = inputTransformation, readOnly = saving, cursorBrush = SolidColor(Ink), textStyle = UserMessageStyle.copy(color = Ink)
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}
