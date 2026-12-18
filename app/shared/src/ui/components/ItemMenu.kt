package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun MoreButton(label: String, click: () -> Unit) {
    IconButton(click, Modifier.size(TouchTarget)) {
        Glyph(AppIcons.More, label, tint = Muted)
    }
}

@Composable
internal fun ItemMenu(state: AppState, item: LibraryItem) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MoreButton("${item.title}操作") { expanded = true }
        PopupMenu(expanded, { expanded = false }, overIcon = true) {
            if (item.kind == Kind.Persona && item.id != state.library.defaultPersona) {
                ActionItem("设为新会话默认身份", AppIcons.User) {
                    state.selectPersona(item, asDefault = true)
                }
                Divider()
            }
            ActionItem("删除${item.kind.label}", AppIcons.Delete, destructive = true) {
                state.deleting = item
            }
        }
    }
}
