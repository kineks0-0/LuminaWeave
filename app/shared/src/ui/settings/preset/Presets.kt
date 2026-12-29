package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.library.ScriptShelf
import io.github.kineks0_0.luminaweave.ui.settings.GroupDivider
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch

@Composable
internal fun PresetPicker(state: AppState, go: (Panel?) -> Unit) {
    PanelTitle("提示词预设") { go(Panel.Options) }
    val chat = state.current
    val scope = rememberCoroutineScope()
    val choices = listOf(null, true, false)
    val selected = choices.indexOf(state.plugins.agentOverride(chat))
    val default = if (state.library.settingsFor(chat.preset).chatAgent) "开" else "关"
    Text("聊天辅助", style = SubheadingStyle)
    SegmentedTabs(selected, 3f) {
        listOf("跟随预设 · $default", "开启", "关闭").forEachIndexed { index, label ->
            SegmentTab(label, selected == index) {
                if (selected != index) scope.launch { state.plugins.setAgentOverride(chat, choices[index]) }
            }
        }
    }
    GroupDivider()
    for (preset in state.library.presets) {
        PanelRow(AppIcons.Sliders, preset.title, selected = state.current.preset == preset) {
            state.selectPreset(preset)
            go(null)
        }
    }
}

private enum class PresetPanel { Select, Rules, Add, Library, Scripts, Format, Preview }

@Composable
internal fun PresetPage(state: AppState) {
    val library = state.library
    var presetId by remember { mutableStateOf(library.preset(0).id) }
    val preset = library.presets.firstOrNull { it.id == presetId } ?: PromptPreset.Standard
    val settings = library.settingsFor(preset)
    var prediction by remember { mutableStateOf(PresetModule.Reply) }
    val modules = listOf(PresetModule.Chat, PresetModule.Compression, prediction)
    val pager = rememberTabPagerState(modules.size)
    val scrolls = remember(preset.id) { PresetModule.entries.associateWith { LazyListState() } }
    val selected = modules[pager.currentPage]
    var sorting by remember { mutableStateOf<PresetModule?>(null) }
    var editing by remember { mutableStateOf<PromptDraft?>(null) }
    var panel by remember { mutableStateOf<PresetPanel?>(null) }
    var query by remember(preset.id, selected) { mutableStateOf<String?>(null) }
    var previous by remember(preset.id, pager.settledPage, prediction) { mutableStateOf<PromptSettings?>(null) }
    var undone by remember(preset.id, pager.settledPage, prediction) { mutableStateOf(false) }
    fun record(before: PromptSettings, after: PromptSettings) {
        if (before == after) return
        val old = before.order(selected)
        val next = after.order(selected)
        if (query == null && (next.size > old.size || after.drafts.size > before.drafts.size)) {
            val ids = old.mapNotNull { it.entry?.id }.toSet()
            val visible = next.filterNot { it.type == BlockType.Format }
            val added = visible.indexOfFirst { it.entry != null && it.entry.id !in ids }
            val draft = after.unattachedDrafts(selected).indexOfFirst { it !in before.drafts }
            if (added >= 0 || draft >= 0) {
                val index = if (added >= 0) added else visible.size + draft
                val header = if (after.showCompressionWarning(selected)) 1 else 0
                scrolls.getValue(selected).requestScrollToItem(header + index)
            }
        }
        previous = before
        undone = false
    }
    fun update(value: PromptSettings) {
        if (value == settings) return
        record(settings, value)
        state.updatePreset(preset, value)
    }
    fun back() {
        if (query != null) query = null else state.panel = null
    }
    DetailPage(preset.title, ::back, {
        TextButton({ panel = PresetPanel.Preview }) { Text("预览") }
    }, contentInset = 0.dp, onTitleClick = { panel = PresetPanel.Select }) {
        UnderlineTabs(listOf("主聊天", "记忆压缩", "输入预测"), pager, edgePadding = PageInset, fixed = true)
        if (state.storageFailed || state.presetSaveFailed) {
            Text("保存失败，请检查本地存储", Modifier.padding(horizontal = PageInset),
                color = MaterialTheme.colorScheme.error)
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
            TabPager(pager, Modifier.fillMaxSize()) { page ->
                val module = modules[page]
                val compressing = module == PresetModule.Compression
                val search = query.takeIf { module == selected }
                Column(Modifier.fillMaxSize().padding(horizontal = PageInset)) {
                    if (search != null) {
                        SearchRow("搜索名称或正文", search, { query = it }, autoFocus = true) {
                            TextButton({ query = null }) { Text("取消") }
                        }
                    } else {
                        if (module.prediction) {
                            SegmentedTabs(if (module == PresetModule.Reply) 0 else 1, 2f) {
                                for (mode in listOf(PresetModule.Reply, PresetModule.Suffix)) {
                                    SegmentTab(mode.label, mode == module) { prediction = mode }
                                }
                            }
                        } else RuleSummary(settings, compressing) { panel = PresetPanel.Rules }
                        Row(Modifier.heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (compressing) "追加提示词" else "提示词顺序", Modifier.weight(1f), style = SubheadingStyle)
                            IconButton({ query = "" }) { Glyph(AppIcons.Search, "查找提示词", IconSizes.Medium) }
                            TextButton({ sorting = module }, enabled = settings.order(module).count { it.type != BlockType.Format } > 1) {
                                Text("排序")
                            }
                            IconButton({ panel = PresetPanel.Add }) { Glyph(AppIcons.Plus, "添加提示词") }
                        }
                    }
                    key(preset.id, module) {
                        PresetBlocks(settings, module, scrolls.getValue(module), search, { editing = it }, ::update)
                    }
                }
            }
            if (!state.storageFailed && !state.savingPreset && panel == null && editing == null && sorting == null) {
                // 预览和抽屉盖住编辑页时，暂停撤销提示，返回后再开始计时。
                val host = remember { SnackbarHostState() }
                SnackbarHost(host) { data ->
                    Snackbar(data, Modifier.widthIn(max = 200.dp), shape = RoundedCornerShape(PanelRadius),
                        containerColor = LocalStyles.current.button, contentColor = OnInk, actionColor = OnInk)
                }
                LaunchedEffect(previous, undone) {
                    val saved = previous
                    if (saved == null && !undone) return@LaunchedEffect
                    val message = when {
                        undone -> "已撤销"
                        settings.drafts.any { it !in saved?.drafts.orEmpty() } -> "已保留草稿"
                        else -> "已保存"
                    }
                    val result = host.showSnackbar(message,
                        actionLabel = if (saved != null) "撤销" else null, duration = SnackbarDuration.Short)
                    previous = null
                    undone = result == SnackbarResult.ActionPerformed
                    if (saved != null && undone) {
                        state.updatePreset(preset, saved)
                    }
                }
            }
        }
    }
    if (panel == PresetPanel.Select) PresetSelectionSheet(state, preset, { panel = null }, { target ->
        if (target == preset) update(target.defaults) else state.updatePreset(target, target.defaults)
    }) {
        presetId = it.id
        panel = null
    }
    if (panel == PresetPanel.Rules) CardSheet("${selected.label}设置", { panel = null }, {
        IconButton({ panel = null }) { Glyph(AppIcons.Close, "关闭设置", IconSizes.Medium) }
    }) {
        PresetRules(settings, selected == PresetModule.Compression, ::update)
        if (selected == PresetModule.Chat) {
            HorizontalDivider()
            if (settings.tavernHelper.scripts.isNotEmpty()) {
                val allowed = state.plugins.presetPermission(preset.id)
                SwitchRow("启用预设脚本", allowed) { state.plugins.allowPresetScripts(preset.id, it) }
                if (!allowed) Text("脚本可自动修改和发送消息、调用模型，可能产生费用。", style = NoteTextStyle)
                HorizontalDivider()
            }
            PanelRow(AppIcons.Document, "预设正则", "${settings.scripts.size} 条") { panel = PresetPanel.Scripts }
            HorizontalDivider()
            PanelRow(AppIcons.Document, "回复格式要求") { panel = PresetPanel.Format }
        }
    }
    if (panel == PresetPanel.Add) CardSheet("添加提示词", { panel = null }) {
        PanelRow(AppIcons.Plus, "新建提示词") {
            panel = null
            editing = PromptDraft(selected, Uuid.random().toString(), "", "",
                if (selected == PresetModule.Compression) PromptRole.User else PromptRole.System)
        }
        HorizontalDivider()
        PanelRow(AppIcons.Book, "从提示词库添加") { panel = PresetPanel.Library }
    }
    DetailOverlay(Unit.takeIf { panel == PresetPanel.Library }) {
        DetailPage("提示词库", { panel = null }) {
            PromptLibrary(library, preset, selected, ::update, { panel = null }) { state.art.uses(preset.id, it) }
        }
    }
    DetailOverlay(sorting) { module ->
        SortPage(settings, module, { sorting = null }) { update(it); sorting = null }
    }
    DetailOverlay(editing) { draft ->
        PresetEditor(state, preset, draft) { before ->
            record(before, library.settingsFor(preset))
            editing = null
        }
    }
    DetailOverlay(Unit.takeIf { panel == PresetPanel.Format }) { ReplyFormatPage(state, preset, { panel = null }, ::update) }
    DetailOverlay(Unit.takeIf { panel == PresetPanel.Scripts }) {
        DetailPage("预设正则", { panel = null }) {
            ScriptShelf(preset.title, settings.scripts) { update(settings.copy(scriptOverrides = it)) }
        }
    }
    DetailOverlay(settings.takeIf { panel == PresetPanel.Preview }) { PresetPreview(it, selected) { panel = null } }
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
private fun RuleSummary(settings: PromptSettings, compressing: Boolean, open: () -> Unit) {
    val summary = if (compressing) {
        val snapshot = if (settings.compression.useSnapshot) "已开启" else "已关闭"
        "主聊天快照$snapshot · 保留 ${settings.keepRecent} 条"
    } else {
        val books = if (settings.worldBooks) "已开启" else "已关闭"
        "世界书$books · 历史上限 ${settings.historyLimit} 条"
    }
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().padding(top = Spacing.Lg.size, bottom = Spacing.Xs.size)
        .semantics { contentDescription = if (compressing) "记忆压缩设置" else "主聊天设置" },
        color = Quiet, shape = RoundedCornerShape(PanelRadius)) {
        Row(Modifier.heightIn(min = TouchTarget).padding(horizontal = RowPadding),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size), verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Sliders, size = IconSizes.Compact)
            Text(summary, Modifier.weight(1f), style = TypeScale.Caption)
            Glyph(AppIcons.ChevronRight, size = IconSizes.Compact, tint = Muted)
        }
    }
}

@Composable
private fun PresetRules(settings: PromptSettings, compressing: Boolean, update: (PromptSettings) -> Unit) {
    val compression = settings.compression
    if (compressing) SwitchRow("引用主聊天快照", compression.useSnapshot) {
        update(settings.copy(compression = compression.copy(useSnapshot = it)))
    } else {
        SwitchRow("聊天辅助", settings.chatAgent) { update(settings.copy(chatAgent = it)) }
        SwitchRow("启用世界书", settings.worldBooks) { update(settings.copy(worldBooks = it)) }
    }
    HorizontalDivider()
    if (compressing) NumberSetting("保留最近原文", settings.keepRecent, 0) { update(settings.copy(keepRecent = it)) }
    else NumberSetting("历史消息上限", settings.historyLimit, 1) { update(settings.copy(historyLimit = it)) }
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
