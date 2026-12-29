package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.rememberAutoSave
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun PresetEditor(state: AppState, preset: PromptPreset, initial: PromptDraft, close: (PromptSettings) -> Unit) {
    val before = remember { state.library.settingsFor(preset) }
    val module = initial.module
    val id = initial.id
    val title = remember {
        when {
            id == null -> initial.title
            before.order(module).any(initial::matches) -> "编辑提示词"
            else -> "新建提示词"
        }
    }
    val shared = remember {
        if (id == null) emptyList() else (before.uses(id) - module).map { it.label } +
            listOfNotNull(state.art.uses(preset.id, id).takeIf { it.isNotBlank() }?.let { "插图分组（$it）" })
    }
    val name = remember { TextFieldState(initial.title, TextRange.Zero) }
    val body = remember { TextFieldState(initial.text, TextRange.Zero) }
    var role by remember { mutableStateOf(initial.role) }
    var full by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var removeFailed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val draft by remember { derivedStateOf { initial.copy(title = name.text.toString(), text = body.text.toString(), role = role) } }
    fun settings() = state.library.settingsFor(preset)
    val saver = rememberAutoSave({ draft }) { state.savePresetEdit(preset, it.save(settings())) }
    val pending = settings().drafts.any { it.id == id && it.module == module }
    fun back() {
        if (full) full = false else saver.flush { close(before) }
    }
    DetailPage(if (full) "正文" else title, ::back, { saver.Status(pending) }, titleInset = TouchTarget * 2) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize()) {
                if (id != null && !full) {
                    Column(Modifier.heightIn(max = this@BoxWithConstraints.maxHeight / 2).verticalScroll(rememberScrollState())) {
                        BasicTextField(name, Modifier.fillMaxWidth().padding(vertical = RowPadding)
                            .semantics { contentDescription = "提示词名称" },
                            lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Ink), textStyle = EntryTitleStyle.copy(color = Ink),
                            decorator = { field ->
                                Box {
                                    if (name.text.isEmpty()) Text("提示词名称", style = EntryTitleStyle, color = Muted)
                                    field()
                                }
                            })
                        HorizontalDivider()
                        SegmentedTabs(role?.ordinal ?: 0, PromptRole.entries.size.toFloat()) {
                            for (choice in PromptRole.entries) SegmentTab(choice.label, choice == role) { role = choice }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = when {
                        shared.isNotEmpty() -> "与${shared.joinToString("、")}共用正文"
                        full -> draft.title.ifBlank { title }
                        else -> "正文"
                    }
                    Text(label, Modifier.weight(1f), style = NoteTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton({ full = !full }) {
                        Glyph(if (full) AppIcons.Close else AppIcons.Expand, if (full) "退出全屏" else "全屏编辑",
                            IconSizes.Medium, Muted)
                    }
                }
                BasicTextField(body, Modifier.weight(1f).fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = "提示词正文" },
                    cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle, decorator = { field ->
                        Box(Modifier.fillMaxSize()) {
                            if (body.text.isEmpty()) Text("输入提示词", style = EditorTextStyle, color = Muted)
                            field()
                        }
                    })
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(vertical = Spacing.Xs.size),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size), verticalAlignment = Alignment.CenterVertically) {
            for (token in listOf("{{char}}", "{{user}}")) {
                PrimaryButton({
                    body.edit {
                        val start = selection.min
                        replace(start, selection.max, token)
                        selection = TextRange(start + token.length)
                    }
                    focus.requestFocus()
                }, contentPadding = PaddingValues(horizontal = RowPadding), background = Quiet) {
                    Text(token, style = TypeScale.Caption)
                }
            }
            Text("${body.text.length} 字", Modifier.weight(1f).wrapContentWidth(Alignment.End), style = NoteTextStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val attached = remember(settings()) { settings().order(module).any(initial::matches) }
            if (pending || id != null && attached) Box {
                MoreButton("提示词操作") { more = true }
                PopupMenu(more, { more = false }, overIcon = true) {
                    if (pending) ActionItem("丢弃草稿") {
                        saver.delete({ state.savePresetEdit(preset, initial.clear(settings())) },
                            { close(before) }, { removeFailed = true })
                    }
                    if (id != null && attached) ActionItem("从编排移除") {
                        saver.delete({
                            val current = draft.save(settings())
                            state.savePresetEdit(preset, draft.clear(current).detach(id, module))
                        }, { close(before) }, { removeFailed = true })
                    }
                }
            }
        }
        if (removeFailed) Text("操作失败，请重试", color = MaterialTheme.colorScheme.error)
    }
}
