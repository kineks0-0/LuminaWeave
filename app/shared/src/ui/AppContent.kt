package io.github.kineks0_0.luminaweave.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import io.github.kineks0_0.luminaweave.ui.chat.LocalChatNavigationPadding
import io.github.kineks0_0.luminaweave.ui.render.LocalChatSettled
import io.github.kineks0_0.luminaweave.ui.render.LocalChatVisible
import androidx.compose.animation.core.animateFloatAsState
import io.github.kineks0_0.luminaweave.ui.render.LocalChatBars
import io.github.kineks0_0.luminaweave.ui.settings.storage.StoragePage
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.RectangleShape
import io.github.kineks0_0.luminaweave.ui.art.ImageErrorDialog
import io.github.kineks0_0.luminaweave.ui.art.WallpaperEdit
import io.github.kineks0_0.luminaweave.ui.art.WallpaperLayer
import io.github.kineks0_0.luminaweave.ui.art.wallpaperColors
import io.github.kineks0_0.luminaweave.ui.art.chatBarColors
import io.github.kineks0_0.luminaweave.ui.art.withWallpaper
import io.github.kineks0_0.luminaweave.ui.art.lightStatusIcons
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StartupState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.chat.BranchOverview
import io.github.kineks0_0.luminaweave.ui.chat.ChatScreen
import io.github.kineks0_0.luminaweave.ui.plugins.PluginHome
import io.github.kineks0_0.luminaweave.ui.plugins.TavernScripts
import io.github.kineks0_0.luminaweave.ui.plugins.panel.LocalTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.panel.rememberTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebMonitor
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.HandleHeight
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.TabPages
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.components.selectionPill
import io.github.kineks0_0.luminaweave.ui.components.softKeyboardVisible
import io.github.kineks0_0.luminaweave.ui.library.character.CharacterImportError
import io.github.kineks0_0.luminaweave.ui.library.character.CharacterEditor
import io.github.kineks0_0.luminaweave.ui.library.RolePanel
import io.github.kineks0_0.luminaweave.ui.library.script.ScriptPage
import io.github.kineks0_0.luminaweave.ui.library.components.DeleteDialog
import io.github.kineks0_0.luminaweave.ui.library.Library
import io.github.kineks0_0.luminaweave.ui.sessions.SessionList
import io.github.kineks0_0.luminaweave.ui.sessions.SessionDialogs
import io.github.kineks0_0.luminaweave.ui.sessions.Sidebar
import io.github.kineks0_0.luminaweave.ui.settings.Settings
import io.github.kineks0_0.luminaweave.ui.settings.developer.PluginLogPage
import io.github.kineks0_0.luminaweave.ui.settings.developer.ModelRequestsPage
import io.github.kineks0_0.luminaweave.ui.settings.developer.DesignSystemPage
import io.github.kineks0_0.luminaweave.ui.settings.DeveloperOptionsPage
import io.github.kineks0_0.luminaweave.ui.settings.AboutPage
import io.github.kineks0_0.luminaweave.ui.settings.UpdateDialog
import io.github.kineks0_0.luminaweave.ui.settings.DisplayPage
import io.github.kineks0_0.luminaweave.ui.settings.storage.DataTransferPage
import io.github.kineks0_0.luminaweave.ui.settings.appearance.SendPreviewPage
import io.github.kineks0_0.luminaweave.ui.settings.appearance.ColorPage
import io.github.kineks0_0.luminaweave.ui.settings.appearance.ChatStylePage
import io.github.kineks0_0.luminaweave.ui.settings.appearance.StreamingPreviewPage
import io.github.kineks0_0.luminaweave.ui.settings.model.ModelServicesPage
import io.github.kineks0_0.luminaweave.ui.settings.preset.PresetPage
import io.github.kineks0_0.luminaweave.ui.settings.WorldBookSettings
import io.github.kineks0_0.luminaweave.ui.library.BookPage
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal val Transition<Tab>.chatSettled: Boolean
    get() = currentState == Tab.Chat && targetState == Tab.Chat && !isRunning

@Composable
internal fun AppContent(
    state: AppState, dark: Boolean, recovery: (@Composable (StartupState.Failed) -> Unit)? = null,
    onStatusBarIconsChanged: (Boolean?) -> Unit = {}, onWelcomeClosed: () -> Unit
) {
    LuminaTheme(dark, state.styles) {
        val colors = MaterialTheme.colorScheme
        val startup = state.startup
        val fade = motionTween<Float>(120)
        val navAlpha by animateFloatAsState(if (startup == StartupState.Loading) .3f else 1f, fade)
        if (startup == StartupState.Loading) {
            LoadingContent()
            return@LuminaTheme
        }
        if (startup is StartupState.Failed) {
            if (recovery != null) recovery(startup) else Text(startup.message, color = Ink)
            return@LuminaTheme
        }
        val ready = startup == StartupState.Ready
        val home = state.plugins.selected()
        val conversation = home == null || state.showingConversation
        val showChat = state.tab == Tab.Chat && home == null && state.currentOrNull != null
        val contentAlpha by animateFloatAsState(if (ready || showChat) 1f else .3f, fade)
        // 隐藏底栏时，聊天留在底层，当前选中的页面叠在上面。
        val root = if (state.showNav) state.tab else Tab.Chat
        val subpage = state.tab.takeUnless { it == root }
        val tabs = updateTransition(root)
        val chatSettled = tabs.chatSettled && subpage == null
        val tavernPanel = if (ready) rememberTavernPanel(state) else null
        val sessionScroll = rememberLazyListState()
        val settingsScroll = rememberScrollState()
        val drawer = rememberDrawerState(DrawerValue.Closed)
        var drawerWidth by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val editing = state.characterDraft != null || state.bookId != null || state.scriptOwner != null
        LaunchedEffect(state.panel, editing, state.bookId) {
            if (state.panel == Panel.Role || editing) focus.clearFocus()
        }
        val closeDrawer: () -> Unit = {
            focus.clearFocus()
            scope.launch { drawer.close() }
        }
        var drawerTab by remember { mutableStateOf<Tab?>(null) }
        LaunchedEffect(root) {
            if (root != drawerTab) drawerTab = null
        }
        val navigateFromDrawer: (Tab) -> Unit = { tab ->
            if (state.showNav) {
                focus.clearFocus()
                scope.launch {
                    launch {
                        snapshotFlow { -drawer.currentOffset >= drawerWidth * .8f }.first { it }
                        drawerTab = tab
                        state.tab = tab
                    }
                    drawer.close()
                }
            } else {
                state.tab = tab
                closeDrawer()
            }
        }
        NavigationBackHandler(
            rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = (state.tab != Tab.Chat || (home != null && state.showingConversation)) &&
                state.panel == null && !editing
        ) {
            if (state.tab == Tab.Chat) state.showingConversation = false
            else state.tab = Tab.Chat
        }
        val chat = state.currentOrNull?.takeIf { ready && root == Tab.Chat && conversation }
        val panel = state.panel
        val wallpaperEdit = if (panel == Panel.Wallpaper && chat != null) {
            remember(chat) { WallpaperEdit(state.art, chat) }
        } else null
        val previewing = wallpaperEdit?.previewing == true
        val wall = wallpaperEdit?.wall ?: chat?.let { state.art.wallpaper(it) ?: state.art.wallpaper(it, true) }
        var samples by remember(wall?.picture) { mutableStateOf<Pair<Color, Color>?>(null) }
        val chatColors = wallpaperColors(wall?.style)
        val bars = chatBarColors(wall?.style, samples, chatColors.page).withWallpaper(wall)
        val tabContent: @Composable (Tab) -> Unit = { tab ->
            when (tab) {
                Tab.Chat -> {
                    val openDrawer: () -> Unit = {
                        focus.clearFocus()
                        scope.launch { drawer.open() }
                    }
                    if (home != null && !state.showingConversation) PluginHome(state, home, openDrawer)
                    else CompositionLocalProvider(LocalChatSettled provides chatSettled, LocalTavernPanel provides tavernPanel,
                        LocalChatVisible provides (tabs.currentState == Tab.Chat || root == Tab.Chat),
                        LocalChatBars provides bars) {
                        ChatScreen(state, overview = { state.panel = Panel.Overview }, openDrawer = openDrawer)
                    }
                }
                Tab.Sessions -> SessionList(state, sessionScroll)
                Tab.Library -> Library(state)
                Tab.Settings -> Settings(state, settingsScroll)
            }
        }
        ModalNavigationDrawer(
            modifier = if (subpage == null) Modifier else Modifier.semantics { hideFromAccessibility() },
            drawerState = drawer,
            gesturesEnabled = ready && state.tab == Tab.Chat,
            scrimColor = OverlayScrim,
            drawerContent = {
                ModalDrawerSheet(
                    drawer, Modifier.fillMaxWidth(.89f).widthIn(max = 370.dp)
                        .onSizeChanged { drawerWidth = it.width },
                    drawerShape = RectangleShape, drawerContainerColor = PanelSurface
                ) {
                    if (ready) {
                        val opening by remember {
                            derivedStateOf { drawer.targetValue == DrawerValue.Open || drawer.currentOffset > -drawerWidth }
                        }
                        // 预排版让出消息列表的首帧，手势或菜单打开时优先响应。
                        val prepared by produceState(false) {
                            snapshotFlow { navAlpha == 1f && contentAlpha == 1f || opening }.first { it }
                            if (!opening) withFrameNanos { }
                            if (!opening && !state.showingConversation && home?.plugin?.native != null) withFrameNanos { }
                            value = true
                        }
                        if (prepared || opening) PanelContent { Sidebar(state, drawer, closeDrawer, navigateFromDrawer) }
                    }
                }
            }
        ) {
            LuminaTheme(chatColors) {
                val edgeChat = state.currentOrNull != null &&
                    conversation && !state.storageFailed && !state.operationFailed
                val safeSides = when {
                    !edgeChat -> WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical
                    else -> WindowInsetsSides.Horizontal
                }
                Box(Modifier.fillMaxSize().background(PageSurface)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(safeSides)).imePadding(),
                    contentAlignment = Alignment.TopCenter) {
                    val bounds = Modifier.widthIn(max = ContentMaxWidth).fillMaxSize()
                    if (wall != null) Box(bounds.then(bars.wallpaper?.capture() ?: Modifier)) { WallpaperLayer(wall) { samples = it } }
                    Column(bounds) {
                        if (ready) state.storageErrorTrace?.let { trace ->
                            val message = if (state.storageFailed) "本地保存失败，请先保留未保存的内容。" else "本地存储操作失败，请重试。"
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(message, Modifier.weight(1f).padding(Spacing.Md.size), color = colors.error)
                                ErrorDetailsButton("$message\n$trace")
                                if (!state.storageFailed) TextButton(state::dismissStorageError) { Text("关闭") }
                            }
                        }
                        val showBottomBar = state.showNav && !softKeyboardVisible() && !previewing
                        Scaffold(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            containerColor = Color.Transparent,
                            contentWindowInsets = WindowInsets(0),
                            bottomBar = {
                                AnimatedVisibility(
                                    showBottomBar,
                                    Modifier.graphicsLayer { alpha = navAlpha }
                                ) {
                                    val tint = if (wall?.style?.bottom == null) Muted
                                        else bars.bottom.compositeOver(PageSurface).foreground()
                                    Navigation(state.tab, if (edgeChat && root == Tab.Chat) Color.Transparent else bars.bottom, tint) {
                                        focus.clearFocus()
                                        if (it == Tab.Chat) state.showingConversation = false
                                        state.tab = it
                                    }
                                }
                            }
                        ) { navigation ->
                            tabs.TabPages(Modifier.fillMaxSize().consumeWindowInsets(navigation).graphicsLayer { alpha = contentAlpha },
                                fromDrawer = root == drawerTab, retainChat = conversation, retainLists = state.showNav) { tab ->
                                if (!ready && (tab != Tab.Chat || !showChat)) {
                                    LoadingContent()
                                    return@TabPages
                                }
                                // 聊天页只给输入控件留位，让消息和模糊背景延伸到导航栏下方。
                                if (tab == Tab.Chat && edgeChat) {
                                    val padding = if (previewing) PaddingValues(bottom = HandleHeight) else navigation
                                    CompositionLocalProvider(LocalChatNavigationPadding provides padding) { tabContent(tab) }
                                } else {
                                    Box(Modifier.fillMaxSize().padding(navigation).safeDrawingPadding()) { tabContent(tab) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!ready) return@LuminaTheme
        if (!state.showNav) {
            DetailOverlay(subpage, enterSpec = tween(320 * LocalMotionScale.current, easing = LinearOutSlowInEasing)) { tab ->
                Surface(Modifier.fillMaxSize(), color = PageSurface) {
                    Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize()) { tabContent(tab) }
                    }
                }
            }
        }
        val detail = when (panel) {
            Panel.Role, Panel.Services, Panel.Overview, Panel.SendPreview, Panel.StreamingPreview,
            Panel.Display, Panel.Colors, Panel.ChatStyle, Panel.Storage, Panel.DataTransfer, Panel.DeveloperOptions, Panel.About, Panel.DesignSystem, Panel.PluginLog, Panel.ModelRequests -> panel
            Panel.Preset, Panel.Books -> panel.takeIf { state.tab == Tab.Settings }
            else -> null
        }
        val lightIcons = if (wall != null && (wall.style.top != null || wall.style.dark != null) && subpage == null && detail == null && !editing &&
            (panel == null || previewing) && !drawer.isOpen && !state.storageFailed && !state.operationFailed) {
            lightStatusIcons(bars.top, samples?.first, wall.style.shade, chatColors.page)
        } else null
        LaunchedEffect(lightIcons) { onStatusBarIconsChanged(lightIcons) }
        DetailOverlay(detail) { page ->
            when (page) {
                Panel.Role -> RolePanel(state, closeDrawer)
                Panel.Services -> ModelServicesPage(state)
                Panel.Display -> DisplayPage(state)
                Panel.Colors -> ColorPage(state)
                Panel.ChatStyle -> ChatStylePage(state)
                Panel.Storage -> StoragePage(state)
                Panel.DataTransfer -> DataTransferPage(state)
                Panel.About -> AboutPage(state.updates) { state.panel = null }
                Panel.DeveloperOptions -> DeveloperOptionsPage(state)
                Panel.PluginLog -> if (state.developerMode) PluginLogPage(state.tavern.session) { state.panel = Panel.DeveloperOptions }
                Panel.ModelRequests -> state.requestLog?.let { log ->
                    ModelRequestsPage(log, state.library.requestTimeInMs) { state.panel = Panel.DeveloperOptions }
                }
                Panel.DesignSystem -> DesignSystemPage { state.panel = Panel.DeveloperOptions }
                Panel.Preset -> PresetPage(state)
                Panel.Books -> WorldBookSettings(state)
                Panel.Overview -> BranchOverview(state.current, state.plugins.native.log(state.current)) { state.panel = null }
                Panel.SendPreview -> SendPreviewPage(state) { state.panel = Panel.Display }
                Panel.StreamingPreview -> StreamingPreviewPage(state) { state.panel = Panel.Display }
                else -> Unit
            }
        }
        ChatPanel(state, panel.takeIf { detail == null }, wallpaperEdit) { next ->
            if (next != Panel.Wallpaper) wallpaperEdit?.save()
            if (panel == Panel.Welcome) onWelcomeClosed()
            state.panel = next
        }
        DetailOverlay(state.bookId) { BookPage(state, it, closeDrawer) { state.bookId = null } }
        DetailOverlay(state.characterDraft) { CharacterEditor(state, it) }
        DetailOverlay(state.scriptOwner) { ScriptPage(state, it) }
        if (tavernPanel != null) TavernScripts(state, tavernPanel, chatSettled,
            chatSettled && !editing && panel == null && !drawer.isOpen && drawer.targetValue == DrawerValue.Closed &&
                conversation)
        WebMonitor(state.webPreferences, state.developerMode)
        CharacterImportError(state)
        SessionDialogs(state)
        state.imageTasks.imageError.value?.let { ImageErrorDialog(it) { state.imageTasks.imageError.value = null } }
        state.updates.prompt?.let { UpdateDialog(state.updates, it) }
        state.deleting?.let { item -> DeleteDialog(state, item) }
    }
}

@Composable
private fun LoadingContent() {
    Box(Modifier.fillMaxSize().background(PageSurface), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun Navigation(current: Tab, background: Color, tint: Color, select: (Tab) -> Unit) {
    // 点击区上下各比胶囊多 4 dp，胶囊下沿距安全区底部 12 dp。
    Row(Modifier.fillMaxWidth().background(background)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        .padding(horizontal = Spacing.Xxl.size)
        .padding(top = Spacing.Xxs.size, bottom = Spacing.Sm.size)
        .selectionPill(current.ordinal, Tab.entries.size.toFloat(), SelectionColor, maxSize = NavigationPillSize)) {
        for (tab in Tab.entries) {
            val selected = current == tab
            val interactions = remember { MutableInteractionSource() }
            val focused by interactions.collectIsFocusedAsState()
            val hovered by interactions.collectIsHoveredAsState()
            val pressed by interactions.collectIsPressedAsState()
            // 只在获得焦点时判断来源，避免按住拖出后补画焦点框。
            val keyboardFocus = remember(focused) { focused && !pressed }
            val icon = when (tab) {
                Tab.Chat -> AppIcons.Chat
                Tab.Sessions -> AppIcons.List
                Tab.Library -> AppIcons.Book
                Tab.Settings -> AppIcons.Settings
            }
            Box(
                Modifier.weight(1f).height(TouchTarget)
                    .selectable(selected, interactionSource = interactions, indication = null,
                        role = androidx.compose.ui.semantics.Role.Tab) { select(tab) }
                    .wrapContentSize().size(NavigationPillSize)
                    .then(when {
                        keyboardFocus && !hovered -> Modifier.border(StrokeWidth.Thin, Muted, CircleShape)
                        hovered && !selected -> Modifier.background(Quiet, CircleShape)
                        else -> Modifier
                    }),
                contentAlignment = Alignment.Center
            ) { Glyph(icon, tab.label, tint = if (selected) SelectionColor.foreground() else tint) }
        }
    }
}
