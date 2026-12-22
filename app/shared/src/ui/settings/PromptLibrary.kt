package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.MenuTitle
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun PromptLibrary(
    library: LibraryData, preset: PromptPreset, module: PresetModule,
    update: (PromptSettings) -> Unit, close: () -> Unit, artUses: (String) -> String = { "" }
) {
    val settings = library.settingsFor(preset)
    var source by remember { mutableStateOf(preset) }
    var editing by remember { mutableStateOf<PromptText?>(null) }
    val local = source == preset
    val entries = library.settingsFor(source).texts
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            MenuTitle(source.title, "选择来源预设", SubheadingStyle) {
                for (choice in library.presets) {
                    Option(choice.title, choice == source) { source = choice }
                }
            }
            Text(if (local) module.label else "复制到「${preset.title}」", style = NoteTextStyle,
                modifier = Modifier.widthIn(max = 160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (local) IconButton({ editing = PromptText("", "") }) { Glyph(AppIcons.Plus, "新建到提示词库") }
        }
        if (entries.isEmpty()) {
            Text("这套预设还没有自定义提示词", Modifier.padding(vertical = GroupSpacing), style = SectionTextStyle)
        }
        LazyColumn {
            items(entries, key = { it.id }) { entry ->
                HorizontalDivider()
                PromptTextRow(entry.title, entry.text, edit = if (local) ({ editing = entry }) else null) {
                    val added = local && settings.order(module).any { it.entry?.id == entry.id }
                    TextButton({
                        update(if (local) settings.attach(entry, module)
                            else settings.copyText(entry, module, library.settingsFor(source)))
                        close()
                    }, enabled = !added) {
                        Text(when { added -> "已添加"; local -> "添加"; else -> "复制并添加" })
                    }
                }
            }
        }
    }
    editing?.let { entry ->
        LibraryEditor(settings, entry, { editing = null }, artUses(entry.id)) { update(it); editing = null }
    }
}

@Composable
internal fun LibraryEditor(settings: PromptSettings, entry: PromptText, close: () -> Unit, artUses: String, save: (PromptSettings) -> Unit) {
    val creating = settings.texts.none { it.id == entry.id }
    var deleting by remember { mutableStateOf(false) }
    val uses = (settings.uses(entry.id).map { it.label } + listOfNotNull(artUses.takeIf { it.isNotBlank() }?.let {
        "插图分组（$it）"
    })).joinToString("、")
    if (deleting) {
        PanelDialog(onDismissRequest = { deleting = false },
            title = { Text("删除「${entry.title}」？") },
            text = { Text(if (uses.isEmpty()) "将从提示词库删除。" else if (artUses.isBlank()) "将从提示词库和${uses}中移除。" else "使用位置：$uses。删除后相关插图分组需重新选择提示词。") },
            confirmButton = { TextButton({ save(settings.deleteText(entry)) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = false }) { Text("取消") } })
    }
    PromptEditorSheet(if (creating) "新建提示词" else "编辑提示词", close, entry.title, entry.text, requireName = true,
        bodyLabel = if (uses.isEmpty()) "正文" else "正文 · 用于$uses", action = {
            if (!creating) TextButton({ deleting = true }) { Text("从库中删除", color = MaterialTheme.colorScheme.error) }
        }) { name, body, _ ->
        val result = entry.copy(title = name, text = body)
        save(if (creating) settings.copy(unusedTexts = settings.unusedTexts + result) else settings.editText(result))
    }
}
