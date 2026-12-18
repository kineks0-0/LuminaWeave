package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageEditor(chat: Conversation, message: ChatMessage, inline: Boolean, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val count = chat.tree.node(message.id).references
    var value by remember { mutableStateOf(TextFieldValue(message.text, TextRange(message.text.length))) }
    var failed by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        scope.launch {
            if (chat.editMessage(message, value.text)) close() else failed = true
        }
    }
    val editor = @Composable {
        BasicTextField(
            value, { value = it },
            Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "消息正文" }
                .inputBackground().padding(16.dp),
            cursorBrush = SolidColor(Ink), textStyle = UserMessageStyle.copy(color = Ink),
            minLines = if (inline) 2 else 6, maxLines = if (inline) 5 else 15
        )
        LaunchedEffect(Unit) { focus.requestFocus() }
        if (failed) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
    }
    val actions = @Composable {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) Text("修改会同步到 ${count} 个分支", Modifier.weight(1f), color = Muted, fontSize = HintTextSize)
            else Spacer(Modifier.weight(1f))
            TextButton(close, enabled = !chat.savingMessage) { Text("取消") }
            PrimaryButton(submit, enabled = !chat.busy && value.text.isNotBlank()) { Text("完成") }
        }
    }
    if (inline) {
        editor()
        actions()
    } else {
        ModalBottomSheet(
            onDismissRequest = { if (!chat.savingMessage) close() },
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            containerColor = PanelSurface
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                Text("编辑消息", Modifier.align(Alignment.CenterHorizontally), style = LocalTextStyle.current.merge(SheetTitleStyle))
                Box(Modifier.weight(1f, fill = false)) { Column { editor() } }
                actions()
            }
        }
    }
}
