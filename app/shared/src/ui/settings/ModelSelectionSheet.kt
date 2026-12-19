package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import io.github.kineks0_0.luminaweave.app.ModelOptions
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSelectionSheet(
    options: ModelOptions, provider: DrawableResource, unit: TokenUnit,
    existing: Set<String>, initial: List<String>, single: Boolean,
    loading: Boolean, error: String?, refresh: () -> Unit,
    close: () -> Unit, selection: MutableState<Set<String>>, apply: (Set<String>) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    var selected by selection
    val ids = remember(options) { (options.available + initial + selected).distinct() }
    val term = query.trim()
    val matches = ids.filter { it.contains(term, ignoreCase = true) && (!onlySelected || it in selected) }
    val selectable = matches.filterNot { it in existing }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = PanelSurface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = SheetInset).padding(bottom = RowPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("选择模型", Modifier.weight(1f), style = SheetTitleStyle)
                IconButton(refresh, enabled = !loading) { Glyph(AppIcons.Retry, "刷新模型列表", 20) }
            }
            SearchRow("搜索模型", query, { query = it })
            if (!single) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${selected.size} / 共 ${ids.size}", Modifier.weight(1f), style = NoteTextStyle)
                Row(Modifier.toggleable(onlySelected, role = Role.Checkbox) { onlySelected = it }
                    .heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(onlySelected, null)
                    Text("只看已选", Modifier.padding(start = IconGap))
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error != null) Text(error, style = NoteTextStyle)
            if (matches.isEmpty() && !loading && error == null) Text("未找到模型", style = NoteTextStyle)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(matches, key = { it }) { id ->
                    val info = remember(options, id) { options.details(id) }
                    val checked = id in selected
                    val added = id in existing
                    val detail = buildList {
                        info.capacity?.let { add(unit.format(it)) }
                        if (info.reasoning || info.effort != null) add("推理")
                        if (info.images) add("图片")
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
                    enabled = !loading) {
                    Text("应用（${selected.size}）")
                }
            }
        }
    }
}
