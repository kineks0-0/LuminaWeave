package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.*
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun CardConversation(
    state: AppState, draft: CharacterDraft, editing: Boolean, close: () -> Unit,
    apply: (CardDialogue, Set<CardField>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var dialogue by remember { mutableStateOf(CardDialogue()) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(emptySet<CardField>()) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scroll = rememberScrollState()
    fun send() {
        val message = input.trim()
        if (message.isEmpty() || job != null) return
        error = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val next = state.askCard(dialogue, draft.role, editing, message)
                ensureActive()
                selected = selected.filterTo(mutableSetOf()) { dialogue.changes[it] == next.changes[it] }
                dialogue = next
                input = ""
            } catch (e: Exception) {
                ensureActive()
                error = (e as? ChatFailure)?.hint ?: "生成失败，请重试"
            } finally {
                job = null
            }
        }
        job?.start()
    }
    DetailPage("对话制卡", { job?.cancel(); close() }, actions = {
        val fields = if (editing) selected else dialogue.changes.keys
        TextButton({ apply(dialogue, fields) }, enabled = fields.isNotEmpty() && job == null) {
            Text(if (editing) "应用" else "填入草稿")
        }
    }, titleInset = TouchTarget * 2) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
            if (dialogue.turns.isEmpty()) {
                Text(if (editing) "想怎么修改「${draft.role.title}」？" else "你想创建怎样的角色？", style = SubheadingStyle)
            }
            for (turn in dialogue.turns) {
                Text(turn.user, Modifier.align(Alignment.End).background(Soft, RoundedCornerShape(Radius.Md))
                    .padding(Spacing.Md.size), style = RowTextStyle)
                Text(turn.reply, style = ReadingTextStyle)
            }
            if (dialogue.turns.isNotEmpty()) {
                val bringIntoView = remember { BringIntoViewRequester() }
                Spacer(Modifier.bringIntoViewRequester(bringIntoView))
                LaunchedEffect(dialogue) { bringIntoView.bringIntoView() }
            }
            for ((field, value) in dialogue.changes) {
                HorizontalDivider()
                if (editing) {
                    CheckRow(field.label, field in selected) { checked ->
                        selected = if (checked) selected + field else selected - field
                    }
                    Text("原文", style = NoteTextStyle)
                    Text(field.read(draft.role).ifEmpty { "（空）" }, style = RowTextStyle, color = Muted)
                    Text("建议", style = NoteTextStyle)
                } else Text(field.label, style = SubheadingStyle)
                Text(value.ifEmpty { "（清空）" }, style = ReadingTextStyle)
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = RowTextStyle) }
        Row(Modifier.fillMaxWidth().padding(vertical = RowPadding), verticalAlignment = Alignment.CenterVertically) {
            AppTextField(input, { input = it; error = null }, Modifier.weight(1f), enabled = job == null,
                placeholder = { Text(if (editing) "描述修改要求" else "输入角色设定") }, maxLines = 4)
            if (job != null) {
                IconButton({ job?.cancel() }) { Glyph(AppIcons.Stop, "停止生成") }
            } else if (error != null) {
                TextButton(::send) { Text("重试") }
            } else IconButton(::send, enabled = input.isNotBlank()) { Glyph(AppIcons.Send, "发送") }
        }
    }
}
