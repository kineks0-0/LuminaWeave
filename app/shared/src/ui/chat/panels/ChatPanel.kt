package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.ui.art.WallpaperPanel
import io.github.kineks0_0.luminaweave.ui.components.FadeThrough
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.components.UnsupportedRow
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.components.Action
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.settings.PresetPicker
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.ui.library.PersonaPicker
import io.github.kineks0_0.luminaweave.ui.settings.ModelPicker
import io.github.kineks0_0.luminaweave.ui.settings.ServiceForm
import io.github.kineks0_0.luminaweave.ui.settings.PredictionSettings
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPanel(state: AppState, target: Panel?, go: (Panel?) -> Unit) {
    var history by remember { mutableStateOf(emptyList<Panel>()) }
    val pages = if (target == null || target == history.lastOrNull()) history
        else history.takeWhile { it != target } + target
    val panel = pages.lastOrNull() ?: return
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
    PanelContent { ChatSheet(state, panel, sheet, back, go) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatSheet(
    state: AppState, panel: Panel, sheet: SheetState, back: (() -> Unit)?, go: (Panel?) -> Unit
) {
    val transition = updateTransition(panel)
    val preview = if (panel == Panel.Preview || transition.currentState == Panel.Preview) {
        promptPreviewContent(state, back ?: { go(null) }) ?: return
    } else null
    var generatingWallpaper by remember(panel) { mutableStateOf(false) }
    val expansion = rememberSheetExpansion(sheet)
    ModalBottomSheet(
        onDismissRequest = { go(null) },
        sheetState = sheet,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = back == null && !generatingWallpaper),
        containerColor = PanelSurface,
        scrimColor = OverlayScrim,
        dragHandle = { ChatSheetHandle(expansion.takeIf { panel == Panel.Model }) }
    ) {
        if (generatingWallpaper || back != null) {
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) {
                if (generatingWallpaper) generatingWallpaper = false else back?.invoke()
            }
        }
        transition.ChatSheetPages(expansion, generatingWallpaper, preview) { page ->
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
                Panel.Memory -> MemoryPanel(state, go)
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
                Panel.Wallpaper -> WallpaperPanel(state, generatingWallpaper, { generatingWallpaper = it }) { go(Panel.Options) }
                Panel.Plugins -> ChatPluginsPanel(state) { go(Panel.Options) }
                Panel.Overview, Panel.Role, Panel.Preview, Panel.Services, Panel.SendPreview, Panel.StreamingPreview,
                Panel.Display, Panel.Colors, Panel.ChatStyle, Panel.Storage, Panel.DataTransfer, Panel.DeveloperOptions, Panel.About, Panel.DesignSystem, Panel.PluginLog, Panel.ModelRequests -> Unit
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Transition<Panel>.ChatSheetPages(
    expansion: SheetExpansion, generatingWallpaper: Boolean,
    preview: (@Composable () -> Unit)?, content: @Composable (Panel) -> Unit
) {
    val sizeSpec = motionTween<IntSize>(TransitionMillis)
    FadeThrough(Modifier.fillMaxWidth(), sizeTransform = SizeTransform { _, _ -> sizeSpec }) { page ->
        if (page == Panel.Preview) {
            preview?.invoke()
            return@FadeThrough
        }
        val limit = if (page == Panel.Model) {
            Modifier.heightIn(max = expansion.contentHeight()).nestedScroll(expansion)
        } else Modifier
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

private val HandleHeight = 39.dp

@Composable
internal fun ChatSheetHandle(expansion: SheetExpansion?) {
    val handle = if (expansion != null) Modifier.nestedScroll(expansion).verticalScroll(rememberScrollState())
        else Modifier
    Box(handle.height(HandleHeight).wrapContentHeight().size(46.dp, 5.dp).background(SheetHandle, CircleShape))
}

internal class SheetExpansion(private val maxGap: Float) : NestedScrollConnection {
    var gap by mutableFloatStateOf(maxGap)
        private set

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun contentHeight() = with(LocalDensity.current) {
        val bottom = BottomSheetDefaults.modalWindowInsets.asPaddingValues().calculateBottomPadding()
        (LocalWindowInfo.current.containerSize.height - gap).toDp() - HandleHeight - bottom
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
