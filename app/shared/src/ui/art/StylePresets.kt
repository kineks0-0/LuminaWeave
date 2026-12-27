package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.Artwork
import io.github.kineks0_0.luminaweave.app.StylePreset
import io.github.kineks0_0.luminaweave.app.artHint
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class StyleChoice(
    val text: String,
    val samples: List<LibraryImage>? = null,
    val selected: Set<LibraryImage> = emptySet(),
    val preset: String? = null
) {
    fun extraInputs(refs: List<LibraryImage>, base: LibraryImage?) =
        samples.orEmpty().filter { it in selected && it !== base && it !in refs }
}

private enum class StyleAction(val label: String) {
    Save("保存为预设"), Update("更新预设"), Rename("重命名"), Delete("删除预设")
}

@Composable
internal fun StylePresets(art: Artwork, choice: StyleChoice, change: (StyleChoice) -> Unit) {
    val presets = art.styles
    val current = presets.find { it.id == choice.preset }
    val canSave = choice.text.isNotBlank() || !choice.samples.isNullOrEmpty()
    var menu by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<StyleAction?>(null) }
    fun select(preset: StylePreset) {
        change(StyleChoice(preset.text, art.stylePictures(preset.id), preset = preset.id))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("我的预设", Modifier.weight(1f), style = RowTextStyle)
        TextButton({ action = StyleAction.Save }, enabled = canSave) {
            Text(if (current == null) "保存为预设" else "另存为")
        }
        if (current != null) Box {
            MoreButton("管理画风预设") { menu = true }
            PopupMenu(menu, { menu = false }, overIcon = true) {
                ActionItem("更新预设", enabled = canSave) { action = StyleAction.Update }
                ActionItem("重命名") { action = StyleAction.Rename }
                ActionItem("删除预设", destructive = true) { action = StyleAction.Delete }
            }
        }
    }
    if (presets.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
        items(presets, key = { it.id }) { preset ->
            FilterChip(current == preset, { select(preset) }, {
                Text(preset.name, Modifier.widthIn(max = PopupMenuMinWidth), maxLines = 1, overflow = TextOverflow.Ellipsis)
            })
        }
    }
    val operation = action ?: return
    val naming = operation == StyleAction.Save || operation == StyleAction.Rename
    var name by remember { mutableStateOf(if (operation == StyleAction.Rename) current!!.name else "") }
    val duplicate = presets.any { it.name == name.trim() && (operation == StyleAction.Save || it != current) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun close() { if (!saving) action = null }
    PanelDialog(::close, {
        Text(if (naming) operation.label else "${operation.label}「${current?.name}」？")
    }, text = {
        Column {
            if (naming) {
                AppTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("预设名称") },
                    singleLine = true, isError = duplicate)
                if (duplicate) Text("已有同名预设", color = MaterialTheme.colorScheme.error)
            } else Text("已使用的画风文字会保留。")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, dismissButton = { TextButton(::close, enabled = !saving) { Text("取消") } }, confirmButton = {
        TextButton({
            saving = true
            scope.launch {
                try {
                    when (operation) {
                        StyleAction.Delete -> {
                            art.deleteStyle(current!!.id)
                            change(StyleChoice(choice.text, emptyList()))
                        }
                        StyleAction.Rename -> art.renameStyle(current!!, name.trim())
                        StyleAction.Save, StyleAction.Update -> {
                            val preset = if (operation == StyleAction.Save) StylePreset(name.trim(), choice.text.trim())
                                else current!!.copy(text = choice.text.trim())
                            val samples = choice.samples.orEmpty()
                            art.saveStyle(preset, samples)
                            val saved = art.stylePictures(preset.id)
                            val selected = saved.filterIndexed { i, _ -> samples[i] in choice.selected }
                            change(StyleChoice(preset.text, saved, selected.toSet(), preset.id))
                        }
                    }
                    action = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.artHint()
                } finally { saving = false }
            }
        }, enabled = !saving && (!naming || name.isNotBlank() && !duplicate)) {
            Text(if (naming) "保存" else operation.label)
        }
    })
}
