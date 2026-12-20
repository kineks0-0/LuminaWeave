package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun Sidebar(state: AppState, drawer: DrawerState, close: () -> Unit) {
    var filter by remember { mutableStateOf<Role?>(null) }
    LaunchedEffect(drawer.currentValue) {
        if (drawer.isClosed) filter = null
    }
    val role = state.library.roles.firstOrNull { it.id == filter?.id }
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = drawer.isOpen && role != null) { filter = null }
    val page = sessionPage(state, "", role?.id, recent = role == null)
    LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 16.dp)) {
        if (role == null) {
            item {
                Text("常用角色", Modifier.padding(10.dp), style = LocalTextStyle.current.merge(FeatureTitleStyle))
                Row(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    for (entry in state.frequentRoles) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(CompactCardRadius)).clickable {
                            filter = entry
                        }.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box {
                                Portrait(entry, Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clip(RoundedCornerShape(CoverRadius)))
                                if (entry in state.library.pinned) {
                                    Box(Modifier.align(Alignment.TopEnd).background(PageSurface, CircleShape)
                                        .border(StrokeWidth.Thin, Ink, CircleShape).padding(4.dp)) {
                                        Glyph(AppIcons.Pin, "已置顶", 14)
                                    }
                                }
                            }
                            Text(entry.title, Modifier.padding(top = 6.dp), fontSize = SectionTextStyle.fontSize,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("最近会话", Modifier.weight(1f), style = LocalTextStyle.current.merge(PanelTitleStyle))
                    TextButton({
                        state.tab = Tab.Sessions
                        close()
                    }) {
                        Text("查看全部", fontSize = ValueTextSize)
                        Glyph(AppIcons.ChevronRight, size = IconSizes.Compact)
                    }
                }
            }
        } else {
            item {
                TextButton({ filter = null }) {
                    Glyph(AppIcons.ChevronLeft)
                    Text("全部会话", style = LocalTextStyle.current.merge(DetailTitleStyle))
                }
                Portrait(role, Modifier.padding(vertical = RowPadding).fillMaxWidth().aspectRatio(2.15f)
                    .clip(RoundedCornerShape(GridCardRadius)))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(role.title, Modifier.weight(1f), style = LocalTextStyle.current.merge(OverviewTitleStyle))
                    TextButton({ state.show(role) }) {
                        Text("角色详情")
                        Glyph(AppIcons.ChevronRight, size = IconSizes.Small)
                    }
                    PrimaryButton({ state.start(role); close() }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Glyph(AppIcons.Plus, size = 17, tint = OnInk)
                        Text("新建会话")
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        items(page.rows, key = { it.first.id }) { (chat, preview) ->
            ChatRow(state, chat, showPortrait = role == null, preview = preview) {
                state.requestOpen(chat)
                close()
            }
        }
        if (page.more) item { LaunchedEffect(page.rows.size) { page.next() } }
    }
}
