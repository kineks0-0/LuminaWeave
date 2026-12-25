package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.ui.art.CharacterArt
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.rememberAvatarPicker
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

internal class TextFieldDraft(val title: String, val value: String, val apply: (String) -> Unit)

@Composable
internal fun CharacterEditor(state: AppState, draft: CharacterDraft) {
    var scripts by remember { mutableStateOf(false) }
    val role = draft.role
    val editing = state.library.roles.any { it.id == role.id }
    val importing = !editing && role.originalJson != null
    val action = if (importing) "导入" else "保存"
    val title = when {
        editing -> "编辑角色"
        importing -> "导入角色卡"
        else -> "新建角色"
    }
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf<TextFieldDraft?>(null) }
    var collision by remember { mutableStateOf<Boolean?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val name = role.title.trim()
    val nameTaken = state.library.roles.any { it.id != role.id && it.title == name }
    val canSave = name.isNotEmpty() && !(editing && nameTaken) && !state.saving && !state.storageFailed
    val scroll = rememberScrollState()
    val pickAvatar = rememberAvatarPicker { image ->
        if (image != null) {
            state.characterDraft = draft.copy(role = role.copy(avatar = image))
            failure = null
        } else failure = "无法读取头像，请重新选择图片"
    }
    fun commit(value: CharacterDraft, start: Boolean) {
        scope.launch {
            if (!state.saveCharacter(value, start)) failure = "保存失败，请检查角色名和本地存储"
        }
    }
    fun save(start: Boolean) {
        val book = draft.book
        if (nameTaken || (book != null && state.library.suggestName(Kind.Book, book.title) != book.title)) {
            collision = start
        } else commit(draft.copy(role = role.copy(title = name)), start)
    }
    DetailPage(title, { if (!state.saving) state.characterDraft = null }, {
        TextButton({ save(false) }, enabled = canSave) { Text(action, fontSize = RowTextStyle.fontSize) }
    }) {
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            val cover = role.avatar != null
            val shape = if (cover) RoundedCornerShape(RoleCoverRadius) else CircleShape
            val size = if (cover) Modifier.fillMaxWidth().aspectRatio(2f) else Modifier.size(108.dp)
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp)
                .then(size).clip(shape).clickable(onClick = pickAvatar)) {
                if (cover) Portrait(role, Modifier.fillMaxSize())
                else Box(Modifier.fillMaxSize().background(Soft))
                Box(Modifier.align(if (cover) Alignment.BottomEnd else Alignment.Center)
                    .padding(10.dp).background(if (cover) PageSurface else Color.Transparent, CircleShape).padding(8.dp)) {
                    Glyph(AppIcons.Camera, "选择头像", if (cover) 19 else 30)
                }
            }
            CharacterArt(state, draft)
            BasicTextField(role.title, { state.characterDraft = draft.copy(role = role.copy(title = it)) },
                Modifier.fillMaxWidth().padding(top = 18.dp).inputBackground(RoundedCornerShape(PanelRadius))
                    .padding(horizontal = 16.dp, vertical = 12.dp).semantics { contentDescription = "角色名称" },
                singleLine = true, cursorBrush = SolidColor(Ink),
                textStyle = RoleNameStyle.copy(color = Ink, textAlign = TextAlign.Center)
            ) { input ->
                Box(contentAlignment = Alignment.Center) {
                    if (role.title.isEmpty()) Text("角色名称", color = Muted, fontSize = RoleNameHintSize)
                    input()
                }
            }
            if (editing && nameTaken) Text("已有同名角色，请修改名称", Modifier.align(Alignment.CenterHorizontally),
                color = MaterialTheme.colorScheme.error)
            Text(role.bio.ifBlank { "添加角色描述" },
                Modifier.fillMaxWidth().clickable {
                    field = TextFieldDraft("角色描述", role.bio) { state.characterDraft = draft.copy(role = role.copy(bio = it)) }
                }.padding(vertical = RowPadding), textAlign = TextAlign.Center, color = Muted, lineHeight = SectionTextStyle.lineHeight,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            val editOpening = { field = TextFieldDraft("开场白", role.opening) { state.characterDraft = draft.withOpening(it) } }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("开场白", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                OpeningPicker(role.openings, role.defaultOpening, { index ->
                    state.characterDraft = draft.copy(role = role.copy(defaultOpening = index))
                }, add = { state.characterDraft = draft.addOpening() },
                    remove = { state.characterDraft = draft.removeOpening(it) })
                IconButton(editOpening) { Glyph(AppIcons.Expand, "编辑开场白", 20) }
            }
            Text(role.opening.ifBlank { "写下第一句对话" },
                Modifier.fillMaxWidth().heightIn(min = 85.dp).clickable(onClick = editOpening).padding(vertical = 10.dp),
                maxLines = 5, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.merge(ReadingTextStyle),
                color = if (role.opening.isBlank()) Muted else Ink)
            HorizontalDivider()
            SettingHeader(expanded) { expanded = !expanded }
            Expandable(expanded) {
                val fields = listOf(
                    TextFieldDraft("性格", role.personality) { state.characterDraft = draft.copy(role = role.copy(personality = it)) },
                    TextFieldDraft("场景", role.scenario) { state.characterDraft = draft.copy(role = role.copy(scenario = it)) },
                    TextFieldDraft("示例对话", role.examples) { state.characterDraft = draft.copy(role = role.copy(examples = it)) }
                )
                for (item in fields) {
                    Row(Modifier.fillMaxWidth().clickable { field = item }.padding(vertical = RowPadding),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, fontWeight = Title)
                        Text(item.value.ifBlank { "添加" }, Modifier.weight(1f).padding(horizontal = 14.dp),
                            color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph(AppIcons.Expand, size = 17)
                    }
                }
            }
            BookLinks(state, draft)
            PanelRow(AppIcons.Document, "角色正则", "${role.scripts.size} 条") { scripts = true }
        }
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!editing) PrimaryButton({ save(true) }, Modifier.fillMaxWidth().padding(vertical = RowPadding).height(54.dp), enabled = canSave) {
            Text("${action}并开始会话", fontSize = RowTextStyle.fontSize, fontWeight = Title)
        }
    }
    DetailOverlay(Unit.takeIf { scripts }) {
        DetailPage("角色正则", { scripts = false }) {
            ScriptShelf(role.title.ifBlank { "角色正则" }, role.scripts) {
                state.characterDraft = draft.copy(role = role.copy(scripts = it))
            }
        }
    }
    DetailOverlay(field) { FullTextEditor(it) { field = null } }
    collision?.let { start ->
        DuplicateNames(state.library, draft, start, { collision = null }) { resolved ->
            collision = null
            commit(resolved, start)
        }
    }
}

@Composable
internal fun FullTextEditor(field: TextFieldDraft, close: () -> Unit) {
    var text by remember { mutableStateOf(field.value) }
    val focus = remember { FocusRequester() }
    DetailPage("编辑${field.title}", close, {
        TextButton({ field.apply(text); close() }) { Text("完成", fontSize = RowTextStyle.fontSize) }
    }) {
        BasicTextField(text, { text = it }, Modifier.fillMaxSize().padding(vertical = 16.dp).inputBackground()
            .padding(16.dp).focusRequester(focus)
            .semantics { contentDescription = field.title },
            cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle)
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
