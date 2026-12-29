package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.ui.art.WallpaperEdit
import io.github.kineks0_0.luminaweave.ui.art.WallpaperPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.memory.InventoryContent
import io.github.kineks0_0.luminaweave.ui.chat.panels.memory.MemoryModelPicker
import io.github.kineks0_0.luminaweave.ui.chat.panels.memory.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.prompt.PromptPreview
import io.github.kineks0_0.luminaweave.ui.chat.panels.prompt.UsagePanel
import io.github.kineks0_0.luminaweave.ui.components.FadeThrough
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.components.UnsupportedRow
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.components.Action
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.components.SheetPages
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.settings.preset.PresetPicker
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.ui.library.persona.PersonaPicker
import io.github.kineks0_0.luminaweave.ui.settings.model.ModelPicker
import io.github.kineks0_0.luminaweave.ui.settings.model.ServiceForm
import io.github.kineks0_0.luminaweave.ui.settings.PredictionSettings
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPanel(state: AppState, target: Panel?, wallpaperEdit: WallpaperEdit? = null, go: (Panel?) -> Unit) {
    var history by remember { mutableStateOf(emptyList<Panel>()) }
    val pages = if (target == null || target == history.lastOrNull()) history
        else history.takeWhile { it != target } + target
    val panel = pages.lastOrNull() ?: return
    // 从消息直接进入会话记忆时也要释放输入框焦点，避免选物品触发草稿续写。
    if (target == Panel.Memory || target == Panel.Inventory) {
        val focus = LocalFocusManager.current
        LaunchedEffect(Unit) { focus.clearFocus() }
    }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    if (target != null) {
        SideEffect { history = pages }
    } else {
        LaunchedEffect(sheet) {
            if (sheet.isVisible) sheet.hide()
            history = emptyList()
        }
    }
    val previous = pages.getOrNull(pages.lastIndex - 1)
    val back: (() -> Unit)? = previous?.let { { go(it) } }
    PanelContent { ChatSheet(state, panel, sheet, wallpaperEdit, back, go) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatSheet(
    state: AppState, panel: Panel, sheet: SheetState, wallpaperEdit: WallpaperEdit?, back: (() -> Unit)?, go: (Panel?) -> Unit
) {
    val transition = updateTransition(panel)
    val expansion = rememberSheetExpansion(sheet)
    val handle = expansion.takeIf { panel == Panel.Model || panel == Panel.Preview || panel == Panel.Memory }
    var full by remember(panel) { mutableStateOf(false) }
    val progress by animateFloatAsState(if (full) 1f else 0f, motionTween(TransitionMillis))
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val radius = Radius.Xxl * (1f - progress)
    var generatingWallpaper by remember(panel) { mutableStateOf(false) }
    val previewing = wallpaperEdit?.previewing == true
    val collapse by animateFloatAsState(if (previewing) 1f else 0f, motionTween(TransitionMillis))
    val scrim = OverlayScrim
    // 下滑关闭的回调会跨面板复用，需使用当前页的退出逻辑。
    val currentGo by rememberUpdatedState(go)
    ModalBottomSheet(
        onDismissRequest = { currentGo(null) },
        modifier = if (collapse == 0f) Modifier else Modifier.dropShadow(BottomSheetDefaults.ExpandedShape) {
            this.radius = PopupMenuElevation.toPx()
            color = ComposerAmbientShadow
            alpha = collapse
            offset = Offset(0f, sheet.requireOffset())
        },
        sheetState = sheet,
        sheetGesturesEnabled = !full && !previewing,
        sheetMaxWidth = lerp(BottomSheetDefaults.SheetMaxWidth, width, progress),
        shape = if (panel == Panel.Preview) RoundedCornerShape(topStart = radius, topEnd = radius)
            else BottomSheetDefaults.ExpandedShape,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = back == null && !generatingWallpaper && !full && !previewing,
            shouldDismissOnClickOutside = !full && !previewing),
        containerColor = if (progress == 0f) PanelSurface else lerp(PanelSurface, PageSurface, progress),
        scrimColor = scrim.copy(alpha = scrim.alpha * (1f - collapse)),
        dragHandle = if (progress == 1f || previewing) null else ({ ChatSheetHandle(handle, 1f - progress) })
    ) {
        if (previewing) {
            val restore = { wallpaperEdit.previewing = false }
            Box(Modifier.fillMaxWidth().draggable(rememberDraggableState { if (it < 0f) restore() }, Orientation.Vertical)
                .clickable(onClickLabel = "返回背景设置", onClick = restore), contentAlignment = Alignment.Center) {
                ChatSheetHandle(null)
            }
        }
        if (!full && (previewing || generatingWallpaper || back != null)) {
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) {
                when {
                    previewing -> wallpaperEdit.previewing = false
                    generatingWallpaper -> generatingWallpaper = false
                    else -> back?.invoke()
                }
            }
        }
        transition.ChatSheetPages(expansion, generatingWallpaper, progress, collapse) { page ->
            val pageBack = remember(page) { back }
            when (page) {
                Panel.Welcome -> {
                    Text("连接聊天模型", Modifier.padding(top = 11.dp), style = LocalTextStyle.current.merge(WelcomeTitleStyle))
                    Spacer(Modifier.height(26.dp))
                    Action("选择服务商") { go(Panel.Model) }
                    TextButton({ go(null) }, Modifier.padding(top = 8.dp).fillMaxWidth().height(54.dp)) {
                        Text("暂时跳过", style = LocalTextStyle.current.merge(SubheadingStyle))
                    }
                }
                Panel.Model -> ModelPicker(state, go, pageBack)
                Panel.Preview -> PromptPreview(state, full, { full = it }, pageBack ?: { go(null) })
                Panel.SummaryModel -> MemoryModelPicker(state, "记忆压缩模型", state.library.summaryModel) {
                    state.selectSummaryModel(it)
                    go(null)
                }
                Panel.OrganizationModel -> MemoryModelPicker(state, "记忆整理模型", state.library.organizationModel) {
                    state.selectOrganizationModel(it)
                    go(null)
                }
                Panel.Prediction -> PredictionSettings(state)
                Panel.PredictionModel -> MemoryModelPicker(state, "预测模型", state.library.predictionModel,
                    back = { go(Panel.Prediction) }) {
                    state.selectPredictionModel(it)
                    go(Panel.Prediction)
                }
                Panel.Memory -> MemoryPanel(state, go, pageBack)
                Panel.Inventory -> {
                    PanelTitle("背包", pageBack)
                    val chat = state.current
                    InventoryContent(chat, state.plugins.native.inventory(chat)) { go(null) }
                }
                Panel.Usage -> UsagePanel(state, go)
                Panel.Service -> ServiceForm(state, back = pageBack) { go(null) }
                Panel.Persona -> PersonaPicker(state, go)
                Panel.Books -> ChatBooksPanel(state) { go(Panel.Options) }
                Panel.Regex -> {
                    val chat = state.current
                    var local by remember(chat.id) { mutableStateOf(false) }
                    PanelTitle("正则") { go(Panel.Options) }
                    if (chat.scriptGroups.all { it.rules.isEmpty() }) Text("暂无正则", color = Muted)
                    else SegmentedTabs(if (local) 1 else 0, 2f) {
                        SegmentTab("全局生效", !local) { local = false }
                        SegmentTab("仅本次会话", local) { local = true }
                    }
                    for (group in chat.scriptGroups) {
                        if (group.rules.isEmpty()) continue
                        Text(group.title, style = NoteTextStyle)
                        for (script in group.rules) {
                            val reason = script.error
                            if (reason != null) {
                                UnsupportedRow(script.name, reason, script.enabled)
                                continue
                            }
                            val override = chat.scriptOverrides[group.key(script)]
                            val checked = if (local) override ?: script.enabled else script.enabled
                            CheckRow(script.name, checked) { enabled ->
                                state.setScriptEnabled(group, script, enabled, local)
                            }
                        }
                    }
                    if (local && chat.scriptOverrides.isNotEmpty()) {
                        TextButton({ chat.scriptOverrides.clear() }) { Text("恢复默认") }
                    }
                }
                Panel.Preset -> PresetPicker(state, go)
                Panel.Opening -> {
                    val chat = state.current
                    PanelTitle("切换开场白", pageBack)
                    for (opening in chat.openings) {
                        Row(Modifier.fillMaxWidth().clickable {
                            chat.selectOpening(opening)
                            go(null)
                        }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(chat.openingLabel(opening), fontWeight = Title)
                                Text(chat.openingText(opening), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            if (opening == chat.active.opening) Glyph(AppIcons.Check, "当前开场白", 20)
                        }
                    }
                }
                Panel.Options -> ChatOptionsPanel(state, go)
                Panel.Wallpaper -> {
                    val edit = remember { checkNotNull(wallpaperEdit) }
                    WallpaperPanel(state, edit, generatingWallpaper, { generatingWallpaper = it }) { go(Panel.Options) }
                }
                Panel.Plugins -> ChatPluginsPanel(state) { go(Panel.Options) }
                Panel.Overview, Panel.Role, Panel.Services, Panel.SendPreview, Panel.StreamingPreview,
                Panel.Display, Panel.Colors, Panel.ChatStyle, Panel.Storage, Panel.DataTransfer, Panel.DeveloperOptions, Panel.About, Panel.DesignSystem, Panel.PluginLog, Panel.ModelRequests -> Unit
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Transition<Panel>.ChatSheetPages(
    expansion: SheetExpansion, generatingWallpaper: Boolean,
    fullProgress: Float, collapse: Float, content: @Composable (Panel) -> Unit
) {
    val sizeSpec = motionTween<IntSize>(TransitionMillis)
    // 保持内容的测量高度，收起抽屉时不改变设置页的滚动位置。
    val preview = if (collapse == 0f) Modifier else Modifier.clipToBounds().layout { measurable, constraints ->
        val page = measurable.measure(constraints)
        layout(page.width, (page.height * (1f - collapse)).toInt()) {
            if (collapse < 1f) page.place(0, 0)
        }
    }
    FadeThrough(Modifier.fillMaxWidth().then(preview), sizeTransform = SizeTransform { _, _ -> sizeSpec }) { page ->
        if (page == Panel.Memory || page == Panel.Plugins) {
            SheetPages {
                if (page == Panel.Memory) {
                    Box(Modifier.fillMaxWidth().height(expansion.contentHeight()).nestedScroll(expansion)) { content(page) }
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())
                        .padding(start = PageInset, end = PageInset, bottom = PageInset)) { content(page) }
                }
            }
            return@FadeThrough
        }
        if (page == Panel.Preview) {
            // 标题和空白区也能拖动弹窗，键盘弹出时保持顶部对齐。
            val drag = if (fullProgress == 0f) Modifier.nestedScroll(expansion)
                .scrollable(rememberScrollableState { 0f }, Orientation.Vertical, reverseDirection = true) else Modifier
            Box(Modifier.fillMaxWidth().height(expansion.contentHeight(fullProgress)).then(drag)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(vertical = Spacing.Sm.size * fullProgress), contentAlignment = Alignment.TopCenter) {
                content(page)
            }
            return@FadeThrough
        }
        val limit = when (page) {
            Panel.Model -> Modifier.heightIn(max = expansion.contentHeight()).nestedScroll(expansion)
            Panel.Wallpaper -> {
                // 抽屉离开屏幕顶部后会释放状态栏空间，保持滚动区域高度不变。
                val insets = BottomSheetDefaults.modalWindowInsets.asPaddingValues()
                val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
                Modifier.heightIn(max = height - insets.calculateTopPadding() - insets.calculateBottomPadding() - HandleHeight)
            }
            else -> Modifier
        }
        val scroll = key(generatingWallpaper) { rememberScrollState() }
        Column(limit.verticalScroll(scroll).padding(start = PageInset, end = PageInset, bottom = PageInset)) {
            content(page)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSheetExpansion(sheet: SheetState): SheetExpansion {
    val maxGap = LocalWindowInfo.current.containerSize.height * 0.1f
    return remember(sheet, maxGap) { SheetExpansion(maxGap) }
}

internal val HandleHeight = 39.dp

@Composable
internal fun ChatSheetHandle(expansion: SheetExpansion?, fraction: Float = 1f) {
    val handle = if (expansion != null) Modifier.nestedScroll(expansion).verticalScroll(rememberScrollState())
        else Modifier
    Box(handle.height(HandleHeight * fraction).wrapContentHeight().size(46.dp, 5.dp)
        .alpha(fraction).background(SheetHandle, CircleShape))
}

internal class SheetExpansion(private val maxGap: Float) : NestedScrollConnection {
    var gap by mutableFloatStateOf(maxGap)
        private set

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun contentHeight(fullProgress: Float = 0f) = with(LocalDensity.current) {
        val bottom = BottomSheetDefaults.modalWindowInsets.asPaddingValues().calculateBottomPadding()
        LocalWindowInfo.current.containerSize.height.toDp() - (gap.toDp() + HandleHeight) * (1f - fullProgress) - bottom
    }

    private fun drag(delta: Float): Offset {
        val previous = gap
        gap = (previous + delta).coerceIn(0f, maxGap)
        return Offset(0f, gap - previous)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0) drag(available.y) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0) drag(available.y) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (gap == 0f || gap == maxGap) return Velocity.Zero
        val projected = gap + available.y * 0.12f
        val target = if (projected < maxGap / 2) 0f else maxGap
        animate(gap, target, initialVelocity = available.y, animationSpec = spring(stiffness = 400f)) { value, _ ->
            gap = value.coerceIn(0f, maxGap)
        }
        return Velocity(0f, available.y)
    }
}
