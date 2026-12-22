package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import io.github.kineks0_0.luminaweave.domain.prompt.PresetModule
import io.github.kineks0_0.luminaweave.domain.prompt.PromptBlock
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.prompt.PromptText
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.MoreButton
import io.github.kineks0_0.luminaweave.ui.components.PopupMenu
import io.github.kineks0_0.luminaweave.data.local.exportPreset
import io.github.kineks0_0.luminaweave.data.local.importPreset
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.platform.rememberJsonSaver
import kotlinx.coroutines.*
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*

private enum class PresetAction(val label: String) {
    Copy("复制预设"), Rename("重命名"), Reset("恢复初始设置"), Delete("删除预设")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PresetSelectionSheet(
    state: AppState, current: PromptPreset, close: () -> Unit,
    reset: (PromptPreset) -> Unit, pick: (PromptPreset) -> Unit
) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val save = rememberJsonSaver { error = "导出预设失败" }
    val choose = rememberFilePicker(FileKind.Json) { data ->
        scope.launch {
            val imported = withContext(Dispatchers.Default) {
                runCatching { importPreset(requireNotNull(data).decodeToString()) }.getOrNull()
            }
            if (imported == null) error = "无法识别酒馆预设 JSON" else {
                var name = imported.title
                var next = 2
                while (state.library.presets.any { it.title == name }) name = "${imported.title}（${next++}）"
                pick(state.addPreset(name, imported.defaults))
            }
        }
    }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        val counts = state.chats.groupingBy { it.preset.id }.eachCount()
        val default = state.library.preset(0)
        Text("提示词预设", Modifier.align(Alignment.CenterHorizontally).padding(bottom = RowPadding),
            style = LocalTextStyle.current.merge(SheetTitleStyle))
        TextButton(choose, Modifier.padding(horizontal = SheetInset)) { Text("导入酒馆预设") }
        error?.let { Text(it, Modifier.padding(horizontal = SheetInset), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = SheetInset), contentPadding = PaddingValues(bottom = RowPadding)) {
            items(state.library.presets, key = { it.id }) { preset ->
                val count = counts[preset.id] ?: 0
                val selected = current == preset
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).selectable(selected) { pick(preset) }
                        .heightIn(min = ItemHeight).padding(vertical = RowPadding),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                        Box(Modifier.size(IconSize), contentAlignment = Alignment.Center) {
                            if (selected) Glyph(AppIcons.Check)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(preset.title, style = RowTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (count > 0) Text("$count 个会话使用", style = NoteTextStyle)
                        }
                        if (preset == default) Surface(shape = RoundedCornerShape(PreviewRadius), color = Quiet) {
                            Text("新会话默认", Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                style = NoteTextStyle, fontSize = HintTextSize)
                        }
                    }
                    PresetMenu(state, preset, count, selected, { reset(preset); close() }, pick) {
                        error = null
                        val settings = state.library.settingsFor(preset)
                        scope.launch {
                            val json = withContext(Dispatchers.Default) { settings.exportPreset(preset.title) }
                            save(preset.title, json)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetMenu(
    state: AppState, preset: PromptPreset, count: Int, editing: Boolean, reset: () -> Unit,
    pick: (PromptPreset) -> Unit, export: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<PresetAction?>(null) }
    val builtIn = preset in PromptPreset.builtIns
    val scope = rememberCoroutineScope()
    Box {
        MoreButton("管理预设 · ${preset.title}") { open = true }
        PopupMenu(open, { open = false }, overIcon = true) {
            if (state.library.preset(0) != preset) {
                ActionItem("设为新会话默认", AppIcons.Check) { state.selectPreset(preset, asDefault = true) }
                Divider()
            }
            ActionItem(PresetAction.Copy.label, AppIcons.Copy) { action = PresetAction.Copy }
            ActionItem("导出预设") { export() }
            if (builtIn) {
                ActionItem(PresetAction.Reset.label, AppIcons.Retry) { action = PresetAction.Reset }
            } else {
                ActionItem(PresetAction.Rename.label, AppIcons.Edit) { action = PresetAction.Rename }
                Divider()
                ActionItem(PresetAction.Delete.label, AppIcons.Delete, destructive = true) { action = PresetAction.Delete }
            }
        }
    }
    val selected = action ?: return
    val naming = selected == PresetAction.Copy || selected == PresetAction.Rename
    var name by remember { mutableStateOf(if (selected == PresetAction.Copy) "${preset.title} 副本" else preset.title) }
    val duplicate = state.library.presets.any {
        it.title == name.trim() && (selected != PresetAction.Rename || it != preset)
    }
    val close = { if (!state.saving) action = null }
    PanelDialog(onDismissRequest = close,
        title = { Text(selected.label) },
        text = {
            when {
                naming -> Column {
                    AppTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                        isError = duplicate, label = { Text("预设名称") })
                    if (duplicate) Text("已有同名预设", color = MaterialTheme.colorScheme.error)
                }
                selected == PresetAction.Reset -> Text(buildString {
                    append("将「${preset.title}」的主聊天、记忆压缩、提示词库和预设正则恢复到初始状态。")
                    append(if (count > 0) "将影响 $count 个会话。" else "当前没有会话使用。")
                })
                else -> {
                    val impact = buildString {
                        append(if (count > 0) "$count 个会话将改用「标准」。" else "当前没有会话使用。")
                        if (state.library.preset(0) == preset) append("新会话将默认使用「标准」。")
                    }
                    val groups = state.art.uses(preset.id)
                    Text("删除「${preset.title}」？$impact" + if (groups.isBlank()) "" else "插图分组「$groups」需重新选择提示词。")
                }
            }
        },
        confirmButton = {
            TextButton({
                when (selected) {
                    PresetAction.Copy -> pick(state.copyPreset(preset, name.trim()))
                    PresetAction.Rename -> state.renamePreset(preset, name.trim())
                    PresetAction.Reset -> reset()
                    PresetAction.Delete -> scope.launch {
                        if (state.deletePreset(preset) && editing) pick(PromptPreset.Standard)
                        action = null
                    }
                }
                if (selected != PresetAction.Delete) action = null
            }, enabled = !state.saving && (!naming || (name.isNotBlank() && !duplicate))) {
                Text(if (naming) "确定" else selected.label)
            }
        },
        dismissButton = { TextButton(close) { Text("取消") } })
}

@Composable
internal fun PromptTextRow(
    label: String, body: String, edit: (() -> Unit)?, active: Boolean = true,
    mark: (@Composable () -> Unit)? = null, role: String? = null, trailing: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = if (expanded) "收起正文" else "展开正文") {
        expanded = !expanded
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 8.dp, bottom = 8.dp, end = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    mark?.invoke()
                    Text(label, Modifier.weight(1f, fill = false), style = RowTextStyle,
                        color = if (active) Ink else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(4.dp))
                    DisclosureArrow(expanded, 16)
                }
                if (!expanded && body.isNotBlank()) Text(body, Modifier.padding(start = if (mark != null) 14.dp else 0.dp),
                    style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (role != null) Text(role, style = NoteTextStyle)
            if (edit != null) IconButton(edit) { Glyph(AppIcons.Edit, "编辑$label", 18, Muted) }
            trailing()
        }
        Expandable(expanded, Modifier.padding(bottom = RowPadding)) {
            if (body.isBlank()) Text("暂无内容", style = NoteTextStyle)
            else Text(body, style = LocalTextStyle.current.merge(PreviewTextStyle))
        }
    }
}

@Composable
internal fun PresetEditor(
    library: LibraryData, preset: PromptPreset, index: Int, module: PresetModule, close: () -> Unit, update: (PromptSettings) -> Unit,
    artUses: (String) -> String = { "" }
) {
    val settings = library.settingsFor(preset)
    val compressing = module == PresetModule.Compression
    val original = settings.order(module).getOrNull(index)
    val entry = original?.entry
    val main = original?.type == BlockType.Main
    val shared = entry?.let { settings.uses(it.id) - module }.orEmpty()
    val title = when {
        main -> original.label(compressing)
        original == null -> "添加提示词"
        else -> "编辑提示词"
    }
    val bodyLabel = if (shared.isEmpty()) "正文" else "与${shared.joinToString("、") { it.label }}共用正文"
    val role = when {
        main -> null
        original != null -> original.messageRole(compressing)
        compressing -> PromptRole.User
        else -> PromptRole.System
    }
    val browse: (@Composable () -> Unit)? = if (original == null) {
        { PromptLibrary(library, preset, module, update, close, artUses) }
    } else null
    PromptEditorSheet(title, close, if (main) null else entry?.title.orEmpty(), original?.text.orEmpty(),
        initialRole = role, bodyLabel = bodyLabel, allowEmpty = main && !compressing, browse = browse, action = {
            if (entry != null) TextButton({
                update(settings.detach(entry.id, module))
                close()
            }) { Text("从编排移除") }
        }) { name, text, selected ->
        val label = name.ifEmpty { BlockType.Text.label }
        update(when {
            original == null -> settings.attach(PromptText(label, text), module, selected)
            entry == null -> settings.replaceBlock(index, original.copy(mainText = text), module)
            else -> settings.replaceBlock(index, original.copy(entry = entry.copy(title = label, text = text), role = selected), module)
        })
        close()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PromptEditorSheet(
    title: String, close: () -> Unit, initialName: String?, initialText: String,
    initialRole: PromptRole? = null, bodyLabel: String = "正文", allowEmpty: Boolean = false, requireName: Boolean = false,
    browse: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit, save: (String, String, PromptRole?) -> Unit
) {
    var browsing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(initialName.orEmpty()) }
    var text by remember { mutableStateOf(initialText) }
    var role by remember { mutableStateOf(initialRole) }
    val focus = remember { FocusRequester() }
    val focusName = initialName == ""
    val focusedField = Modifier.fillMaxWidth().focusRequester(focus)
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = SheetInset, vertical = 8.dp)) editor@{
            Text(title, Modifier.align(Alignment.CenterHorizontally), style = LocalTextStyle.current.merge(SheetTitleStyle))
            if (browse != null) {
                SegmentedTabs(if (browsing) 1 else 0, 2f, Modifier.fillMaxWidth().padding(top = RowPadding)) {
                    SegmentTab("新建", !browsing) { browsing = false }
                    SegmentTab("提示词库", browsing) { browsing = true }
                }
                if (browsing) {
                    browse()
                    return@editor
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initialName != null) AppTextField(name, { name = it },
                    if (focusName) focusedField else Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true)
                role?.let { selected ->
                    SegmentedTabs(selected.ordinal, 3f, Modifier.fillMaxWidth()) {
                        for (choice in PromptRole.entries) {
                            SegmentTab(choice.label, selected == choice) { role = choice }
                        }
                    }
                }
                AppTextField(text, { text = it }, if (focusName) Modifier.fillMaxWidth() else focusedField,
                    label = { Text(bodyLabel) }, placeholder = { Text("可使用 {{char}} 和 {{user}}") },
                    minLines = if (initialRole == null) 4 else 3, maxLines = 12)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                action()
                Spacer(Modifier.weight(1f))
                TextButton(close) { Text("取消") }
                val canSave = (allowEmpty || text.isNotBlank()) && (!requireName || name.isNotBlank())
                PrimaryButton({ save(name.trim(), text, role) }, enabled = canSave) { Text("完成", fontSize = RowTextStyle.fontSize) }
            }
        }
        LaunchedEffect(sheet.currentValue, browsing) {
            if (!browsing && sheet.currentValue == SheetValue.Expanded) focus.requestFocus()
        }
    }
}
