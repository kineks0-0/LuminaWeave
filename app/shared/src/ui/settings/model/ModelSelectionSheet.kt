package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.ModelDraft
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun ManualModels(existing: Set<String>, close: () -> Unit, add: (List<String>) -> Unit) {
    var text by remember { mutableStateOf("") }
    val ids = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it !in existing }.distinct().toList()
    AlertDialog(onDismissRequest = close, title = { Text("手动添加") }, text = {
        Column {
            AppTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("模型 ID") },
                placeholder = { Text("每行一个模型 ID") }, minLines = 3, maxLines = 7)
            if (ids.isEmpty() && text.isNotBlank()) Text("这些模型已在列表中", style = NoteTextStyle)
        }
    }, dismissButton = { TextButton(close) { Text("取消") } }, confirmButton = {
        TextButton({ add(ids) }, enabled = ids.isNotEmpty()) { Text("添加（${ids.size}）") }
    })
}

private val outputFilters = listOf(null, Modality.Text, Modality.Image, Modality.Decisions)
private val Modality?.filterLabel get() = if (this == Modality.Image) "图像" else this?.label ?: "全部"

@Composable
internal fun ModelOutputFilter(output: Modality?, select: (Modality?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }, Modifier.heightIn(min = TouchTarget),
            contentPadding = PaddingValues(start = Spacing.Lg.size, end = Spacing.Sm.size)) {
            Text(output.filterLabel, fontSize = ValueTextSize)
            Spacer(Modifier.width(Spacing.Xs.size))
            MenuArrow(expanded, "筛选模型类型", IconSizes.Compact)
        }
        PopupMenu(expanded, { expanded = false }) {
            for (type in outputFilters) Option(type.filterLabel, output == type) { select(type) }
        }
    }
}

internal class ModelListState {
    val scroll = LazyListState()
    var query by mutableStateOf("")
    var output by mutableStateOf<Modality?>(null)
    var onlySelected by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSelectionSheet(
    source: ModelSource, unit: TokenUnit, existing: Set<String>, initial: List<String>, single: Boolean,
    close: () -> Unit, selection: MutableState<Set<String>>, direct: Boolean, apply: (Set<String>) -> Unit
) {
    var selected by selection
    var manual by remember { mutableStateOf(false) }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = SheetInset).padding(bottom = RowPadding)) {
            ModelChoices(source, unit, existing, selected, single, initial,
                onManualAdd = if (direct) ({ manual = true }) else null) {
                if (single) apply(it) else selected = it
            }
            Row(Modifier.padding(top = RowPadding), horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                TextButton({
                    selected = initial.toSet()
                    close()
                }, Modifier.weight(1f).heightIn(min = TouchTarget)) { Text("取消") }
                if (!single) PrimaryButton({ apply(selected) }, Modifier.weight(2f).heightIn(min = TouchTarget),
                    enabled = !source.loading && (!direct || selected.isNotEmpty())) {
                    Text("应用（${selected.size}）")
                }
            }
        }
    }
    if (manual) ManualModels(existing + selected, { manual = false }) {
        selected = selected + it
        source.batchList.query = ""
        source.batchList.output = null
        manual = false
    }
}

@Composable
internal fun ColumnScope.ModelChoices(
    source: ModelSource, unit: TokenUnit, existing: Set<String>, selected: Set<String>,
    single: Boolean = false, initial: List<String> = emptyList(), drafts: Map<String, ModelDraft> = emptyMap(),
    edit: ((ModelDraft) -> Unit)? = null, onManualAdd: (() -> Unit)? = null, change: (Set<String>) -> Unit
) {
    val list = if (single) source.singleList else source.batchList
    val query = list.query
    val onlySelected = list.onlySelected
    val options = source.options
    val provider = source.service?.icon ?: chatCompletionsIcon
    val builtIn = source.service?.decisionProvider != null
    val error = source.error
    val ready = source.fetched || error != null || selected.isNotEmpty()
    val loading = !ready || source.loading
    val fullPage = edit != null
    var local by remember(options) { mutableStateOf(false) }
    val available = remember(options, local) { if (local) options.local else options.available }
    val ids = remember(available, initial, selected) { (available + initial + selected).distinct() }
    fun showLocal() {
        local = true
        list.onlySelected = false
        list.query = ""
        list.output = null
    }
    if (fullPage && ids.isEmpty()) {
        Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            if (loading) CircularProgressIndicator()
            if (error != null) ModelListError(source, error, local, ::showLocal)
        }
        return
    }
    val term = query.trim()
    val output = list.output
    val filtered = term.isNotEmpty() || output != null || onlySelected
    val matches = remember(options, ids, output, term, onlySelected, selected, drafts) {
        ids.filter { id ->
            val draft = drafts[id]
            (!onlySelected || id in selected) &&
                (term.isEmpty() || id.contains(term, true) || draft?.displayName?.contains(term, true) == true) &&
                (output == null || output in (draft?.model?.modalities ?: options.details(id).modalities).output)
        }
    }
    val selectable = remember(matches, existing) { matches.filterNot { it in existing } }
    val count = if (filtered) "匹配 ${matches.size}" else "共 ${ids.size}"
    val refresh: @Composable () -> Unit = {
        if (!builtIn && error == null) IconButton({ source.load(refresh = true) }, enabled = !loading) {
            Glyph(AppIcons.Retry, "刷新模型列表", IconSizes.Medium, LocalContentColor.current)
        }
    }
    if (!fullPage) Row(verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size),
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text("选择模型", style = SheetTitleStyle)
            if (ready) Text(count, style = NoteTextStyle)
        }
        refresh()
        if (onManualAdd != null) TextButton(onManualAdd, contentPadding = PaddingValues(horizontal = Spacing.Xs.size)) {
            Text("手动添加")
        }
    }
    SearchRow("搜索模型", query, { list.query = it }) {
        if (!options.imagesOnly && !options.decisionsOnly) ModelOutputFilter(output) {
            list.output = it
            list.scroll.requestScrollToItem(0)
        }
        if (fullPage) refresh()
    }
    if (fullPage && !single) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("已选 ${selected.size} / $count", Modifier.weight(1f), style = NoteTextStyle)
        if (selectable.isNotEmpty()) {
            val all = selectable.all { it in selected }
            TextButton({ change(if (all) selected - selectable.toSet() else selected + selectable) }) {
                Text(if (all) "取消全选" else if (filtered) "全选结果" else "全选")
            }
        }
        Row(Modifier.toggleable(onlySelected, role = Role.Checkbox) { list.onlySelected = it }
            .heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
            CheckIndicator(onlySelected)
            Text("只看已选", Modifier.padding(start = IconGap))
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (builtIn) Text("内置模型", style = NoteTextStyle)
    if (error != null) ModelListError(source, error, local, ::showLocal)
    if (matches.isEmpty() && !loading && (error == null || filtered)) Text("未找到模型", style = NoteTextStyle)
    AnimatedVisibility(
        visible = ready, modifier = Modifier.weight(1f, fill = fullPage),
        enter = expandVertically(motionTween(TransitionMillis), expandFrom = Alignment.Top) +
            fadeIn(motionTween(TransitionMillis))
    ) {
        LazyColumn(state = list.scroll) {
            items(matches, key = { it }) { id ->
                val info = remember(options, id) { options.details(id) }
                val checked = id in selected
                val added = id in existing
                val draft = drafts[id]
                val types = draft?.model?.modalities ?: info.modalities
                val detail = if (!local && options.missing(id)) "本次未返回" else buildList {
                    if (types.chat) {
                        (draft?.model?.takeUnless { it.estimated }?.capacity ?: info.capacity)?.let { add(unit.format(it)) }
                        if (info.reasoning || info.effort != null) add("推理")
                    }
                    if (types != Modalities()) add(types.label)
                }.joinToString(" · ")
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().toggleable(checked, enabled = !added,
                    role = if (single) Role.RadioButton else Role.Checkbox) {
                    change(if (single) setOf(id) else if (it) selected + id else selected - id)
                }.heightIn(min = ItemHeight).padding(vertical = Spacing.Xs.size),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                    if (single) RadioButton(checked, null, enabled = !added) else CheckIndicator(checked, !added)
                    Glyph(modelIcon(id, provider), size = IconSizes.Medium, tint = Color.Unspecified)
                    Column(Modifier.weight(1f)) {
                        Text(draft?.displayName?.ifBlank { id } ?: id, style = RowTextStyle, color = if (added) Muted else Ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (detail.isNotEmpty()) Text(detail, style = NoteTextStyle)
                    }
                    if (added) Text("已添加", style = NoteTextStyle)
                    else if (draft != null && edit != null) IconButton({ edit(draft) }) {
                        Glyph(AppIcons.Sliders, "编辑${draft.title}", IconSizes.Medium, Muted)
                    }
                }
            }
        }
    }
    if (!single && !fullPage) Row(verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f)) {
            val padding = PaddingValues(horizontal = Spacing.Xs.size)
            TextButton({ change(selected + selectable) }, enabled = selectable.any { it !in selected },
                contentPadding = padding) {
                Text(if (filtered) "全选结果" else "全选")
            }
            TextButton({ change(selected - selectable.toSet()) }, enabled = selectable.any { it in selected },
                contentPadding = padding) {
                Text(if (filtered) "取消选中结果" else "全不选")
            }
        }
        FilterChip(onlySelected, {
            list.onlySelected = !onlySelected
            list.scroll.requestScrollToItem(0)
        }, label = { Text("只看已选 ${selected.size}") }, enabled = onlySelected || selected.isNotEmpty(),
            leadingIcon = if (onlySelected) {
                { Glyph(AppIcons.Check, size = IconSizes.Small, tint = LocalContentColor.current) }
            } else null,
            shape = CircleShape, border = null, colors = FilterChipDefaults.filterChipColors(containerColor = Soft),
            contentPadding = PaddingValues(horizontal = Spacing.Xs.size))
    }
}

@Composable
private fun ModelListError(source: ModelSource, message: String, local: Boolean, showLocal: () -> Unit) {
    val partial = source.options.available.isNotEmpty()
    if (!partial && !local) Text(message, style = NoteTextStyle, color = WarningInk)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (partial || local) Text(if (local) "本地模型库" else message, Modifier.weight(1f),
            style = NoteTextStyle, color = if (local) Muted else WarningInk)
        TextButton({ source.load(refresh = true) }) { Text("重新获取") }
        if (!partial && !local && source.options.local.isNotEmpty()) {
            TextButton(showLocal) { Text("从本地模型库选择") }
        }
    }
}
