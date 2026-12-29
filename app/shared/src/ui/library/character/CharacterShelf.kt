package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.ui.components.FadeThrough
import io.github.kineks0_0.luminaweave.ui.components.GridSwitch
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.components.SearchRow
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun CharacterShelf(
    roles: List<Role>, previews: Map<String, String?>, query: String, grid: Boolean, search: (String) -> Unit, setGrid: (Boolean) -> Unit,
    show: (Role) -> Unit, menu: @Composable (LibraryItem) -> Unit
) {
    val listScroll = rememberLazyGridState()
    val gridScroll = rememberLazyGridState()
    SearchRow("搜索角色", query, search, Modifier.padding(horizontal = PageInset)) {
        GridSwitch(grid, Modifier.offset(x = ActionInset)) {
            if (grid) listScroll.requestScrollToItem(gridScroll.firstVisibleItemIndex)
            else gridScroll.requestScrollToItem(listScroll.firstVisibleItemIndex)
            setGrid(!grid)
        }
    }
    var firstPage by remember { mutableStateOf(true) }
    if (roles.isEmpty()) {
        Text("没有找到角色", Modifier.padding(horizontal = PageInset, vertical = RowPadding), color = Muted)
        return
    }
    // 首次收到角色时分两帧测量，搜索和切换布局时保持完整列表。
    if (firstPage) LaunchedEffect(Unit) { withFrameNanos { firstPage = false } }
    FadeThrough(grid, Modifier.fillMaxSize()) { showGrid ->
        val scroll = if (showGrid) gridScroll else listScroll
        val items = if (firstPage && scroll.firstVisibleItemIndex == 0) roles.take(4) else roles
        CharacterItems(items, previews, showGrid, scroll, show, menu)
    }
}

@Composable
private fun CharacterItems(
    roles: List<Role>, previews: Map<String, String?>, grid: Boolean, scroll: LazyGridState, show: (Role) -> Unit,
    menu: @Composable (LibraryItem) -> Unit
) {
    LazyVerticalGrid(GridCells.Fixed(if (grid) 2 else 1), state = scroll,
        horizontalArrangement = Arrangement.spacedBy(GridGap),
        verticalArrangement = if (grid) Arrangement.spacedBy(GridGap) else Arrangement.Top,
        contentPadding = if (grid) PaddingValues(horizontal = PageInset, vertical = Spacing.Sm.size) else ListContentPadding) {
        items(roles, key = { it.id }) { role ->
            val open = Modifier.animateItem().clip(RoundedCornerShape(if (grid) GridCardRadius else SessionRadius))
                .clickable { show(role) }
            if (grid) {
                Column(open) {
                    Portrait(role, Modifier.fillMaxWidth().aspectRatio(1.28f).clip(RoundedCornerShape(GridCardRadius)))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(role.title, Modifier.weight(1f).padding(start = 4.dp), fontWeight = Title,
                            fontSize = RowTextStyle.fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        menu(role.item)
                    }
                }
            } else {
                Row(open.padding(horizontal = IconGap, vertical = RowPadding), verticalAlignment = Alignment.CenterVertically) {
                    Portrait(role, Modifier.size(ListPortraitSize).clip(CircleShape))
                    Column(Modifier.weight(1f).padding(start = IconGap)) {
                        Text(role.title, style = RowTextStyle, fontWeight = Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val preview = previews[role.id] ?: role.bioPreview
                        if (preview.isNotBlank()) Text(preview, Modifier.padding(top = 4.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = SecondaryInk, fontSize = ValueTextSize)
                    }
                    menu(role.item)
                }
            }
        }
    }
}
