package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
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

internal class ModelListState {
    val scroll = LazyListState()
    var query by mutableStateOf("")
    var onlySelected by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSelectionSheet(
    source: ModelSource, unit: TokenUnit, existing: Set<String>, initial: List<String>, single: Boolean,
    close: () -> Unit, selection: MutableState<Set<String>>, direct: Boolean, apply: (Set<String>) -> Unit
) {
    val list = if (single) source.singleList else source.batchList
    val query = list.query
    val onlySelected = list.onlySelected
    val options = source.options
    val provider = source.service?.icon ?: chatCompletionsIcon
    val error = source.error
    val ready = source.fetched || error != null
    val loading = !ready || source.loading
    var selected by selection
    var manual by remember { mutableStateOf(false) }
    val ids = remember(options, initial, selected) { (options.available + initial + selected).distinct() }
    val term = query.trim()
    val matches = remember(ids, term, onlySelected, selected) {
        if (term.isEmpty() && !onlySelected) ids
        else ids.filter { it.contains(term, ignoreCase = true) && (!onlySelected || it in selected) }
    }
    val selectable = remember(matches, existing) { matches.filterNot { it in existing } }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = SheetInset).padding(bottom = RowPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("选择模型", Modifier.weight(1f), style = SheetTitleStyle)
                if (direct) TextButton({ manual = true }) { Text("手动添加") }
                IconButton({ source.load(refresh = true) }, enabled = !loading) { Glyph(AppIcons.Retry, "刷新模型列表", 20) }
            }
            SearchRow("搜索模型", query, { list.query = it })
            if (!single) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${selected.size} / 共 ${ids.size}", Modifier.weight(1f), style = NoteTextStyle)
                Row(Modifier.toggleable(onlySelected, role = Role.Checkbox) { list.onlySelected = it }
                    .heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(onlySelected, null)
                    Text("只看已选", Modifier.padding(start = IconGap))
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error != null) Text(error, style = NoteTextStyle)
            if (matches.isEmpty() && !loading && error == null) Text("未找到模型", style = NoteTextStyle)
            AnimatedVisibility(
                visible = ready, modifier = Modifier.weight(1f, fill = false),
                enter = expandVertically(motionTween(TransitionMillis), expandFrom = Alignment.Top) +
                    fadeIn(motionTween(TransitionMillis))
            ) {
                LazyColumn(state = list.scroll) {
                    items(matches, key = { it }) { id ->
                        val info = remember(options, id) { options.details(id) }
                        val checked = id in selected
                        val added = id in existing
                        val detail = buildList {
                            if (info.modalities.chat) {
                                info.capacity?.let { add(unit.format(it)) }
                                if (info.reasoning || info.effort != null) add("推理")
                            }
                            if (info.modalities != Modalities()) add(info.modalities.label)
                        }.joinToString(" · ")
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().toggleable(checked, enabled = !added,
                            role = if (single) Role.RadioButton else Role.Checkbox) {
                            if (single) apply(setOf(id))
                            else selected = if (it) selected + id else selected - id
                        }.heightIn(min = ItemHeight).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                            if (single) RadioButton(checked, null, enabled = !added) else Checkbox(checked, null, enabled = !added)
                            Glyph(modelIcon(id, provider), size = 20, tint = Color.Unspecified)
                            Column(Modifier.weight(1f)) {
                                Text(id, style = RowTextStyle, color = if (added) Muted else Ink,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (detail.isNotEmpty()) Text(detail, style = NoteTextStyle)
                            }
                            if (added) Text("已添加", style = NoteTextStyle)
                        }
                    }
                }
            }
            if (!single) Row(horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                TextButton({ selected = selected + selectable }, enabled = selectable.any { it !in selected }) {
                    Text(if (query.isBlank()) "全选" else "全选结果")
                }
                TextButton({ selected = selected - selectable.toSet() }, enabled = selectable.any { it in selected }) {
                    Text(if (query.isBlank()) "全不选" else "取消选中结果")
                }
            }
            Row(Modifier.padding(top = RowPadding), horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                TextButton({
                    selected = initial.toSet()
                    close()
                }, Modifier.weight(1f).heightIn(min = TouchTarget)) { Text("取消") }
                if (!single) PrimaryButton({ apply(selected) }, Modifier.weight(2f).heightIn(min = TouchTarget),
                    enabled = !loading && (!direct || selected.isNotEmpty())) {
                    Text("应用（${selected.size}）")
                }
            }
        }
    }
    if (manual) ManualModels(existing + selected, { manual = false }) {
        selected = selected + it
        list.query = ""
        manual = false
    }
}
