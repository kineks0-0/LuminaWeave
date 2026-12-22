package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.*
import io.github.kineks0_0.luminaweave.sdk.Book
import io.github.kineks0_0.luminaweave.sdk.HomePlugin
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.plugin.SelectedView
import io.github.kineks0_0.luminaweave.domain.plugin.ViewAction
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun PluginHome(state: AppState, view: SelectedView, drawer: () -> Unit) {
    val roles by remember(state) { derivedStateOf { state.library.roles.associateBy { it.id } } }
    var choosing by remember(view) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(ToolbarHeight).padding(horizontal = PageInset - ActionInset),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(drawer) { Glyph(AppIcons.Menu, "打开会话侧边栏", 34) }
            Text(view.label, Modifier.weight(1f), style = PanelTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton({ state.showingConversation = true }) { Text("继续聊天") }
            IconButton({ state.tab = Tab.Settings }) { Glyph(AppIcons.Settings, "设置") }
        }
        val click: (ViewAction) -> Unit = click@{ action ->
            if (action is ViewAction.OpenRole && state.plugins.selected()?.plugin === view.plugin && state.tab == Tab.Chat &&
                !state.showingConversation && state.panel == null) {
                val role = state.library.roles.find { it.id == action.id } ?: return@click
                val matches = state.sessions.filter { it.role.id == role.id }
                when (matches.size) {
                    0 -> state.show(role)
                    1 -> state.requestOpen(matches.single())
                    else -> choosing = action.id
                }
            }
        }
        val native = view.plugin.native
        if (native is HomePlugin) {
            val books = remember(roles) { roles.values.filter { it.id != "Assistant" }.map { Book(it.id, it.title) } }
            native.Home(books, { id, modifier -> Portrait(roles.getValue(id), modifier) }) { click(ViewAction.OpenRole(it)) }
        } else PluginContent(view, roles, click = click) {
            LaunchedEffect(Unit) { state.showingConversation = true }
        }
    }
    val role = roles[choosing] ?: return
    PanelDialog(onDismissRequest = { choosing = null },
        title = { Text(role.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (chat in state.sessions.filter { it.role.id == role.id }) {
                    Text(chat.title, Modifier.fillMaxWidth().clickable {
                        choosing = null
                        state.requestOpen(chat)
                    }.padding(vertical = RowPadding), style = RowTextStyle)
                }
            }
        },
        confirmButton = { TextButton({ choosing = null; state.show(role) }) { Text("角色详情") } },
        dismissButton = { TextButton({ choosing = null }) { Text("取消") } })
}
