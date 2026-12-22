package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import io.github.kineks0_0.luminaweave.domain.prompt.PresetModule
import io.github.kineks0_0.luminaweave.domain.prompt.PromptBlock
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.data.local.unsupportedMarkers
import io.github.kineks0_0.luminaweave.ui.components.UnsupportedRow
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.components.PromptSourceMark
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.components.TabPager
import io.github.kineks0_0.luminaweave.ui.components.rememberTabPagerState
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.ui.library.ScriptShelf
import kotlinx.coroutines.launch

@Composable
internal fun PresetPicker(state: AppState, go: (Panel?) -> Unit) {
    PanelTitle("提示词预设") { go(Panel.Options) }
    for (preset in state.library.presets) {
        PanelRow(AppIcons.Sliders, preset.title, selected = state.current.preset == preset) {
            state.selectPreset(preset)
            go(null)
        }
    }
}

@Composable
internal fun PresetPage(state: AppState) {
    val library = state.library
    var presetId by remember { mutableStateOf(library.preset(0).id) }
    val preset = library.presets.firstOrNull { it.id == presetId } ?: PromptPreset.Standard
    val settings = library.settingsFor(preset)
    val unsupported = remember(settings.tavernSource) { settings.tavernSource?.let(::unsupportedMarkers).orEmpty() }
    var prediction by remember { mutableStateOf(PresetModule.Reply) }
    val modules = listOf(PresetModule.Chat, PresetModule.Compression, prediction)
    val pager = rememberTabPagerState(modules.size)
    val scope = rememberCoroutineScope()
    val scrolls = remember(preset.id) { modules.map { ScrollState(0) } }
    val selected = modules[pager.currentPage]
    var sorting by remember(preset.id) { mutableStateOf(false) }
    var editing by remember(preset.id) { mutableStateOf<Int?>(null) }
    var scripts by remember(preset.id) { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var previous by remember(preset.id, pager.settledPage, prediction) { mutableStateOf<PromptSettings?>(null) }
    var undone by remember(preset.id, pager.settledPage, prediction) { mutableStateOf(false) }
    var format by remember(preset.id) { mutableStateOf(false) }
    val idle = !sorting
    fun update(value: PromptSettings) {
        if (value == settings) return
        previous = settings
        undone = false
        state.updatePreset(preset, value)
    }
    fun back() {
        when {
            editing != null -> editing = null
            sorting -> sorting = false
            else -> state.panel = null
        }
    }
    if (format) {
        ReplyFormatPage(state, preset, { format = false }, ::update)
        return
    }
    DetailPage(if (sorting) "调整顺序" else preset.title, ::back, {
        if (sorting) TextButton({ sorting = false }) { Text("完成") }
        else TextButton({ preview = true }) { Text("预览") }
    }, contentInset = 0.dp, onTitleClick = if (sorting) null else ({ selecting = true })) {
        val agentWeight = .65f
        SegmentedTabs(pager.currentPage, modules.size + agentWeight,
            Modifier.padding(horizontal = PageInset, vertical = Spacing.Sm.size), pager) {
            for ((index, module) in modules.withIndex()) {
                SegmentTab(if (module.prediction) "输入预测" else module.label, pager.currentPage == index, enabled = idle) {
                    scope.launch { pager.selectTab(index) }
                }
            }
            SegmentTab("Agent", selected = false, enabled = false, weight = agentWeight) {}
        }
        if (state.storageFailed || state.presetSaveFailed) {
            Text("保存失败，请检查本地存储", Modifier.padding(horizontal = PageInset),
                color = MaterialTheme.colorScheme.error)
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
            TabPager(pager, Modifier.fillMaxSize(), userScrollEnabled = idle) { page ->
                val module = modules[page]
                val compressing = module == PresetModule.Compression
                val order = settings.order(module)
                val indexes = order.indices.filter { order[it].type != BlockType.Format }
                val blocks = indexes.map { order[it] }
                val label = if (compressing) "追加提示词" else "提示词顺序"
                val content = Modifier.fillMaxSize().padding(horizontal = PageInset)
                if (sorting && page == pager.currentPage) Box(content) {
                    PresetSorter(blocks, compressing, settings.worldBooks) { from, to ->
                        update(settings.move(indexes[from], indexes[to], module))
                    }
                } else Column(content.verticalScroll(scrolls[page])) {
                    if (module.prediction) {
                        SegmentedTabs(if (module == PresetModule.Reply) 0 else 1, 2f) {
                            for (mode in listOf(PresetModule.Reply, PresetModule.Suffix)) {
                                SegmentTab(mode.label, mode == module, enabled = idle) { prediction = mode }
                            }
                        }
                    } else PresetRules(settings, compressing, idle, ::update)
                    if (module == PresetModule.Chat) PanelRow(AppIcons.Document, "预设正则", "${settings.scripts.size} 条") { scripts = true }
                    Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                        TextButton({ editing = order.size }, enabled = idle) { Text("添加") }
                        if (blocks.size > 1) TextButton({ sorting = true }, enabled = idle) { Text("排序") }
                    }
                    if (compressing && blocks.none { it.enabled && it.text.isNotBlank() }) {
                        Text("请启用至少一条压缩提示词", color = MaterialTheme.colorScheme.error)
                    }
                    blocks.forEachIndexed { index, block ->
                        HorizontalDivider()
                        key(preset.id, block.entry?.id ?: block.type) {
                            PresetRow(block, compressing, settings.worldBooks, { editing = indexes[index] }) {
                                update(settings.replaceBlock(indexes[index], block.copy(enabled = it), module))
                            }
                        }
                    }
                    if (module == PresetModule.Chat) for (marker in unsupported) {
                        HorizontalDivider()
                        UnsupportedRow(marker.title, "暂不支持预设占位符：${marker.id}", marker.enabled)
                    }
                    if (module == PresetModule.Chat) {
                        HorizontalDivider()
                        PanelRow(AppIcons.Document, "回复格式要求") { format = true }
                    }
                }
            }
            if (!state.storageFailed && !state.savingPreset && !preview && !selecting && editing == null) {
                // 预览和抽屉盖住编辑页时，暂停撤销提示，返回后再开始计时。
                val host = remember { SnackbarHostState() }
                SnackbarHost(host) { data ->
                    Snackbar(data, Modifier.widthIn(max = 200.dp), shape = RoundedCornerShape(PanelRadius),
                        containerColor = LocalStyles.current.button, contentColor = OnInk, actionColor = OnInk)
                }
                LaunchedEffect(previous, undone) {
                    val saved = previous
                    if (saved == null && !undone) return@LaunchedEffect
                    val result = host.showSnackbar(if (undone) "已撤销" else "已保存",
                        actionLabel = if (saved != null) "撤销" else null, duration = SnackbarDuration.Short)
                    previous = null
                    undone = result == SnackbarResult.ActionPerformed
                    if (saved != null && undone) {
                        state.updatePreset(preset, saved)
                        if (sorting && saved.order(selected).size < 2) sorting = false
                    }
                }
            }
        }
    }
    if (selecting) PresetSelectionSheet(state, preset, { selecting = false }, { target ->
        if (target == preset) update(target.defaults) else state.updatePreset(target, target.defaults)
    }) {
        presetId = it.id
        selecting = false
    }
    editing?.let { index ->
        PresetEditor(library, preset, index, selected, { editing = null }, ::update) { state.art.uses(preset.id, it) }
    }
    DetailOverlay(Unit.takeIf { scripts }) {
        DetailPage("预设正则", { scripts = false }) {
            ScriptShelf(preset.title, settings.scripts) { update(settings.copy(scriptOverrides = it)) }
        }
    }
    DetailOverlay(settings.takeIf { preview }) { PresetPreview(it, selected) { preview = false } }
}

internal fun PromptBlock.label(compressing: Boolean) = when (type) {
    BlockType.Main -> if (compressing) "压缩指令" else title
    BlockType.Scene, BlockType.Format -> "扩展：$title"
    else -> title
}

@Composable
internal fun PromptBlock.SourceMark(compressing: Boolean, worldBooks: Boolean) {
    PromptSourceMark(if (compressing) "压缩指令" else type.label, enabled && (!bookGroup || worldBooks))
}

@Composable
private fun PresetRow(
    block: PromptBlock, compressing: Boolean, worldBooks: Boolean,
    edit: () -> Unit, change: (Boolean) -> Unit
) {
    val paused = block.bookGroup && !worldBooks
    val label = block.label(compressing)
    if (block.editable) {
        PromptTextRow(label, block.text, edit, active = block.enabled,
            mark = { block.SourceMark(compressing, worldBooks) },
            role = if (block.entry != null) block.messageRole(compressing).label else null) {
            Switch(block.enabled, change)
        }
        return
    }
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
        block.SourceMark(compressing, worldBooks)
        Text(label, Modifier.weight(1f).padding(end = IconGap), style = RowTextStyle,
            color = if (paused || !block.enabled) Muted else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.width(TouchTarget), contentAlignment = Alignment.Center) {
            Glyph(AppIcons.ReadOnly, "正文只读", 16, Muted.copy(alpha = .8f))
        }
        // 暂停或没有开关时也保留开关列，保证只读标记与编辑按钮对齐。
        Box(Modifier.widthIn(min = 52.dp), contentAlignment = Alignment.Center) {
            if (paused) Text("已暂停", style = NoteTextStyle)
            else if (block.type != BlockType.Turn) Switch(block.enabled, change)
        }
    }
}

@Composable
private fun PresetRules(settings: PromptSettings, compressing: Boolean, idle: Boolean, update: (PromptSettings) -> Unit) {
    val compression = settings.compression
    val label = if (compressing) "保留最近原文" else "历史消息上限"
    val value = if (compressing) settings.keepRecent else settings.historyLimit
    var editing by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), color = Quiet, shape = RoundedCornerShape(PanelRadius)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                Text(if (compressing) "引用主聊天快照" else "启用世界书", Modifier.weight(1f), style = RowTextStyle)
                Switch(if (compressing) compression.useSnapshot else settings.worldBooks, {
                    update(if (compressing) settings.copy(compression = compression.copy(useSnapshot = it))
                        else settings.copy(worldBooks = it))
                }, enabled = idle)
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable(enabled = idle) { editing = true }.heightIn(min = ItemHeight),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = RowTextStyle)
                Text("$value 条", fontSize = ValueTextSize)
                Glyph(AppIcons.ChevronRight, size = 20, tint = Muted)
            }
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(value.toString()) }
        val number = text.toIntOrNull()?.takeIf { it >= (if (compressing) 0 else 1) }
        val focus = remember { FocusRequester() }
        PanelDialog(onDismissRequest = { editing = false }, title = { Text(label) },
            text = {
                AppTextField(text, { if (it.all(Char::isDigit)) text = it }, Modifier.focusRequester(focus),
                    singleLine = true, isError = number == null, suffix = { Text("条") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            },
            confirmButton = {
                TextButton({
                    if (number != null) {
                        update(if (compressing) settings.copy(keepRecent = number) else settings.copy(historyLimit = number))
                        editing = false
                    }
                }, enabled = number != null) { Text("完成") }
            },
            dismissButton = { TextButton({ editing = false }) { Text("取消") } })
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
internal fun NumberSetting(label: String, value: Int, min: Int, unit: String = "条", change: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        AppTextField(text, { input ->
            if (input.all(Char::isDigit)) {
                text = input
                input.toIntOrNull()?.takeIf { it >= min }?.let(change)
            }
        }, Modifier.width(110.dp), singleLine = true, suffix = { Text(unit) },
            isError = (text.toIntOrNull() ?: -1) < min, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
}
