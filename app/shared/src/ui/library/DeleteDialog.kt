package io.github.kineks0_0.luminaweave.ui.library

import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun DeleteDialog(state: AppState, item: LibraryItem) {
    val character = item.kind == Kind.Character
    val impact = state.library.impact(item, if (character) state.sessions else state.chats)
    val drafts = state.chats.count { chat ->
        character && chat.role.id == item.id && chat.status == ChatStatus.Draft && chat.branches.any { it.draft.isNotEmpty() }
    }
    val replace = impact.isNotEmpty() && item.requiresReplacementWhenUsed
    val options = state.library.items.filter { it.kind == item.kind && it != item }
    var selected by remember(item) { mutableStateOf<LibraryItem?>(null) }
    val cancel = { if (!state.saving) state.deleting = null }
    AlertDialog(
        onDismissRequest = cancel,
        containerColor = PanelSurface,
        title = {
            val title = if (item.kind == Kind.Model) state.library.modelLabel(item.id) else item.title
            Text("删除「$title」？", fontWeight = Title)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (drafts > 0) Text("将同时删除 $drafts 份新对话草稿")
                if (impact.isNotEmpty()) {
                    val label = when (item.kind) {
                        Kind.Character, Kind.Persona -> "将替换以下引用"
                        Kind.Book -> "将清除以下关联和设置"
                        Kind.Model -> "以下选择将清空，发送前需重新选择模型"
                    }
                    Text(label, color = Muted)
                    Text(impact.joinToString("、"), Modifier.padding(vertical = 10.dp), lineHeight = SectionTextStyle.lineHeight)
                }
                if (replace) {
                    Text(if (options.isEmpty()) "请先新建其他${item.kind.label}" else "选择替代${item.kind.label}",
                        Modifier.padding(top = 8.dp), fontWeight = Title)
                    for (option in options) {
                        Row(Modifier.fillMaxWidth().clickable { selected = option }.padding(vertical = RowPadding),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(option.title, Modifier.weight(1f), fontSize = ValueTextSize)
                            if (selected == option) Glyph(AppIcons.Check, "已选择", 20)
                        }
                    }
                }
                if (state.storageFailed) Text("保存失败，资料未删除", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({ state.confirmDelete(selected) },
                enabled = !state.storageFailed && !state.saving && (!replace || selected != null),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text(if (replace) "替换并删除" else "删除") }
        },
        dismissButton = { TextButton(cancel, enabled = !state.saving) { Text("取消") } }
    )
}
