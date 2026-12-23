package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Sidebar(state: AppState, drawer: DrawerState, close: () -> Unit, navigate: (Tab) -> Unit) {
    var filter by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<Role?>(null) }
    val role = filter?.let { id -> state.library.roles.firstOrNull { it.id == id } }
    val rail = rememberLazyListState()
    // 关闭时先准备会话和操作区，下一帧再测量横向角色列表。
    var railReady by remember { mutableStateOf(drawer.isOpen || drawer.targetValue == DrawerValue.Open) }
    if (!railReady) LaunchedEffect(Unit) { withFrameNanos { railReady = true } }
    val railEntrance = Modifier.revealOnLoad(railReady && state.frequentRoles.isNotEmpty(), drawer)
    val recent = rememberLazyListState()
    val filtered = key(role?.id) { rememberLazyListState() }
    LaunchedEffect(drawer.currentValue) {
        if (drawer.isClosed) {
            searching = false
            filter = null
        }
    }
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = drawer.isOpen && (searching || role != null)) {
        if (searching) searching = false else filter = null
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        if (searching) {
            var query by remember { mutableStateOf("") }
            val results = key(query) { rememberLazyListState() }
            SidebarSessions(state, null, query, results, drawer, close) {
                SearchRow("搜索会话标题或角色名", query, { query = it }, autoFocus = true) {
                    TextButton({ searching = false }) { Text("取消") }
                }
            }
        } else {
            val enter = fadeIn(motionTween(TransitionMillis))
            val exit = fadeOut(motionTween(FeedbackMillis))
            SharedTransitionLayout {
                AnimatedContent(role, transitionSpec = {
                    enter togetherWith exit
                }) { selected ->
                    val visibility = this
                    val portrait: @Composable (Role, Modifier) -> Unit = { entry, size ->
                        Portrait(entry, size.sharedElement(rememberSharedContentState(entry.id), visibility)
                            .clip(RoundedCornerShape(GridCardRadius)))
                    }
                    SidebarSessions(state, selected, null, if (selected == null) recent else filtered, drawer, close) {
                        if (selected == null) {
                            Text("LuminaWeave", Modifier.padding(vertical = 18.dp), style = WelcomeTitleStyle)
                            Text("角色", style = SectionTextStyle)
                            if (railReady) RoleRail(state, rail, railEntrance, close, { filter = it.id }, { exporting = it }, portrait)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("最近会话", Modifier.weight(1f), style = SectionTextStyle)
                                TextButton({ navigate(Tab.Sessions) }) {
                                    Text("查看全部", style = TypeScale.Caption)
                                    Glyph(AppIcons.ChevronRight, size = IconSizes.Small)
                                }
                            }
                        } else {
                            TextButton({ filter = null }) {
                                Glyph(AppIcons.ChevronLeft)
                                Text("全部会话")
                            }
                            portrait(selected, Modifier.fillMaxWidth().aspectRatio(2.15f))
                            Row(Modifier.padding(vertical = RowPadding), verticalAlignment = Alignment.CenterVertically) {
                                Text(selected.title, Modifier.weight(1f), style = OverviewTitleStyle,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton({ state.show(selected) }) { Text("角色详情") }
                                PrimaryButton({ state.start(selected); close() },
                                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text("新建会话") }
                            }
                        }
                    }
                }
            }
        }
        SidebarActions(Modifier.align(Alignment.BottomCenter), { searching = true }, navigate)
    }
    CharacterExportSheet(state, exporting) { exporting = null }
}

@Composable
private fun Modifier.revealOnLoad(ready: Boolean, drawer: DrawerState): Modifier {
    if (remember(ready) { ready && drawer.isClosed && drawer.targetValue == DrawerValue.Closed }) return this
    val progress = remember { Animatable(0f) }
    val spec = motionTween<Float>(TransitionMillis)
    LaunchedEffect(ready) {
        if (ready) progress.animateTo(1f, spec)
    }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 6.dp.toPx()
    }
}

@Composable
private fun LazyItemScope.fadeInOnInsert() = Modifier.animateItem(
    fadeInSpec = motionTween(FeedbackMillis), placementSpec = null, fadeOutSpec = null
)

@Composable
private fun RoleRail(
    state: AppState, scroll: LazyListState, modifier: Modifier, close: () -> Unit, select: (Role) -> Unit, export: (Role) -> Unit,
    portrait: @Composable (Role, Modifier) -> Unit
) {
    val roles = state.frequentRoles
    val pins = state.library.pinned.size
    LazyRow(modifier, state = scroll, horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        itemsIndexed(roles, key = { _, role -> role.id }) { index, role ->
            val pinned = index < pins
            var menu by remember { mutableStateOf(false) }
            Row(fadeInOnInsert()) {
                if (pins > 0 && index == pins) {
                    VerticalDivider(Modifier.padding(end = 12.dp, top = 7.dp).height(46.dp))
                }
                Box {
                    Column(Modifier.width(64.dp).clip(RoundedCornerShape(CompactCardRadius))
                        .combinedClickable(onClick = { select(role) }, onLongClick = { menu = true }),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        portrait(role, Modifier.size(60.dp))
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (pinned) {
                                Glyph(AppIcons.Pin, "已置顶", 13, CoverInitial)
                                Spacer(Modifier.width(3.dp))
                            }
                            Text(role.title, fontSize = HintTextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    PopupMenu(menu, { menu = false }) {
                        ActionItem("新建会话", AppIcons.Plus) { state.start(role); close() }
                        ActionItem("角色详情", AppIcons.User) { state.show(role) }
                        ActionItem(if (pinned) "取消置顶" else "置顶", AppIcons.Pin) {
                            state.togglePin(role)
                            if (!pinned) scroll.requestScrollToItem(0)
                        }
                        ActionItem("编辑角色", AppIcons.Edit) { state.editCharacter(role) }
                        ActionItem("导出角色", AppIcons.Document) { export(role) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarSessions(
    state: AppState, role: Role?, query: String?, scroll: LazyListState, drawer: DrawerState, close: () -> Unit,
    header: @Composable ColumnScope.() -> Unit
) {
    val limit = remember(scroll) { scroll.firstVisibleItemIndex + 30 }
    val page = sessionPage(state, query.orEmpty().trim(), role?.id, limit)
    val entrance = Modifier.revealOnLoad(!page.loading, drawer)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = query == null && maxHeight < 420.dp
        Column {
            if (!short) Column(Modifier.padding(horizontal = 18.dp), content = header)
            // 复用滚动位置时，空列表会先把首个可见项重置为 0。
            if (page.loading) return@Column
            // 隐藏时分帧测量首屏会话，打开侧栏时直接交给 LazyColumn 布局。
            var prepared by remember {
                val preload = query == null && role == null && drawer.isClosed &&
                    drawer.targetValue == DrawerValue.Closed && page.rows.size > 4 && scroll.firstVisibleItemIndex == 0
                mutableIntStateOf(if (preload) 4 else Int.MAX_VALUE)
            }
            if (prepared != Int.MAX_VALUE) LaunchedEffect(Unit) {
                withFrameNanos { prepared = 8 }
                withFrameNanos { prepared = Int.MAX_VALUE }
            }
            val rows = if (prepared < page.rows.size && drawer.targetValue == DrawerValue.Closed)
                page.rows.subList(0, prepared) else page.rows
            LazyColumn(entrance, state = scroll, contentPadding = PaddingValues(bottom = 86.dp)) {
                if (short) item { Column(Modifier.padding(horizontal = 18.dp), content = header) }
                if (page.rows.isEmpty()) item {
                    Text(if (query.isNullOrBlank()) "暂无会话" else "没有找到会话",
                        Modifier.padding(18.dp), style = SectionTextStyle)
                }
                items(rows, key = { it.first.id }) { (chat, preview) ->
                    val animate = remember { drawer.isOpen || drawer.targetValue == DrawerValue.Open }
                    val modifier = if (animate) fadeInOnInsert() else Modifier
                    Box(modifier.padding(horizontal = 10.dp)) {
                        ChatRow(state, chat, showPortrait = role == null, compact = true, preview = preview) {
                            state.requestOpen(chat)
                            close()
                        }
                    }
                }
                if (page.more && rows.size == page.rows.size) item { LaunchedEffect(page.rows.size) { page.next() } }
            }
        }
    }
}

@Composable
private fun SidebarActions(modifier: Modifier, search: () -> Unit, navigate: (Tab) -> Unit) {
    val fade = Brush.verticalGradient(listOf(Color.Transparent, PanelSurface.copy(alpha = .6f), PanelSurface.copy(alpha = .88f)))
    Row(modifier.fillMaxWidth().background(fade).padding(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        PrimaryButton({ navigate(Tab.Library) }, Modifier.height(TouchTarget),
            contentPadding = PaddingValues(horizontal = 18.dp)) {
            Glyph(AppIcons.Book, size = IconSizes.Medium, tint = OnInk)
            Spacer(Modifier.width(IconGap))
            Text("资料库")
        }
        Surface(shape = CircleShape, color = Soft, shadowElevation = 2.dp) {
            Row(Modifier.padding(horizontal = 4.dp)) {
                IconButton(search) { Glyph(AppIcons.Search, "搜索会话") }
                IconButton({ navigate(Tab.Settings) }) { Glyph(AppIcons.Settings, "设置") }
            }
        }
    }
}
