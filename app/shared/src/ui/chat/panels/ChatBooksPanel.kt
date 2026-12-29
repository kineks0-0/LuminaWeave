package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.library.components.BookLinkSheet
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun ChatBooksPanel(state: AppState, back: () -> Unit) {
    val library = state.library
    val chat = state.current
    val selection = library.chatBooks[chat.id] ?: ChatBooks()
    var linking by remember { mutableStateOf(false) }
    PanelTitle("世界书", back)
    PanelRow(AppIcons.Book, "本会话关联", "${selection.linked.size} 本") { linking = true }
    if (linking) BookLinkSheet("本会话关联", library, selection.linked, { linking = false }) {
        state.updateChatBooks(selection.copy(linked = it))
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    val uses = library.bookUses(chat)
    if (!library.settingsFor(chat.preset).usesBooks) {
        Text("当前预设已关闭世界书", color = Muted)
    } else if (uses.isEmpty()) Text("暂无关联世界书", color = Muted)
    for (use in uses) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(library.name(use.id).orEmpty(), fontWeight = Title)
                val status = if (use.disabled) " · 本会话已停用" else ""
                Text(use.label.ifEmpty { "当前无来源" } + status, color = Muted, fontSize = NoteTextStyle.fontSize)
            }
            TextButton({ state.updateChatBooks(selection.setEnabled(use.id, enabled = use.disabled)) }) {
                Text(if (use.disabled) "恢复" else "在本会话停用")
            }
        }
    }
}
