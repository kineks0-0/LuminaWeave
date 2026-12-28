package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.domain.character.withLocationPath
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.ui.art.CharacterArt
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.rememberInputState
import io.github.kineks0_0.luminaweave.ui.components.rememberAvatarPicker
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.SwitchRow
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

internal class TextFieldDraft(val title: String, val value: String, val hint: String = "", val apply: (String) -> Unit)

@Composable
internal fun CharacterEditor(state: AppState, draft: CharacterDraft) {
    var scripts by remember { mutableStateOf(false) }
    var makingCard by remember { mutableStateOf(false) }
    val role = draft.role
    val editing = remember { state.library.roles.any { it.id == role.id } }
    val importing = !editing && draft.fromCard
    val hasScripts = role.tavernScripts.isNotEmpty()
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
    val saver = if (editing) rememberAutoSave({ state.characterDraft ?: draft }) { value ->
        val proposed = value.role.title.trim()
        val invalid = proposed.isEmpty() || state.library.suggestName(Kind.Character, proposed, role.id) != proposed
        val title = if (invalid) state.library.role(role.id).title else proposed
        state.saveCharacter(value.copy(role = value.role.copy(title = title)), false, keepEditing = true,
            draftName = value.role.title.takeIf { invalid })
    } else null
    val scroll = rememberScrollState()
    val pickAvatar = rememberAvatarPicker { image ->
        if (image != null) {
            state.characterDraft = draft.copy(role = role.copy(avatar = image))
            failure = null
        } else failure = "无法读取头像，请重新选择图片"
    }
    fun commit(value: CharacterDraft, start: Boolean) {
        scope.launch {
            val card = if (importing && hasScripts) value.copy(allowCardScripts = draft.allowCardScripts ?: true) else value
            if (!state.saveCharacter(card, start)) failure = "保存失败，请检查角色名和本地存储"
        }
    }
    fun save(start: Boolean) {
        val book = draft.book
        if (nameTaken || (book != null && state.library.suggestName(Kind.Book, book.title) != book.title)) {
            collision = start
        } else commit(draft.copy(role = role.copy(title = name)), start)
    }
    fun back() {
        if (saver != null) saver.flush { state.characterDraft = null }
        else if (!state.saving) state.characterDraft = null
    }
    fun change(update: (CharacterDraft) -> CharacterDraft) {
        state.characterDraft = update(state.characterDraft ?: draft)
    }
    DetailPage(title, ::back, {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ makingCard = true }) { Glyph(AppIcons.Sparkle, "对话制卡") }
            if (saver == null) {
                TextButton({ save(false) }, enabled = canSave, contentPadding = PaddingValues(0.dp)) {
                    Text(action, fontSize = RowTextStyle.fontSize, maxLines = 1)
                }
            } else if (!saver.failed) saver.Status(state.library.drafts(role.id).name != null)
        }
    }, titleInset = TouchTarget) {
        if (saver?.failed == true) Box(Modifier.align(Alignment.End)) { saver.Status() }
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            val cover = role.avatar != null
            val shape = if (cover) RoundedCornerShape(RoleCoverRadius) else CircleShape
            val size = if (cover) Modifier.fillMaxWidth().aspectRatio(2f) else Modifier.size(108.dp)
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = RowPadding)
                .then(size).clip(shape).clickable(onClick = pickAvatar)) {
                if (cover) Portrait(role, Modifier.fillMaxSize())
                else Box(Modifier.fillMaxSize().background(Soft))
                Box(Modifier.align(if (cover) Alignment.BottomEnd else Alignment.Center)
                    .padding(10.dp).background(if (cover) PageSurface else Color.Transparent, CircleShape).padding(Spacing.Sm.size)) {
                    Glyph(AppIcons.Camera, "选择头像", if (cover) IconSizes.Medium else IconSizes.Large)
                }
            }
            CharacterArt(state, draft)
            val nameField = rememberInputState(role.title) { title -> change { it.copy(role = it.role.copy(title = title)) } }
            BasicTextField(nameField.state,
                Modifier.fillMaxWidth().padding(top = 18.dp).inputBackground(RoundedCornerShape(PanelRadius))
                    .padding(horizontal = Spacing.Lg.size, vertical = RowPadding).semantics { contentDescription = "角色名称" },
                inputTransformation = nameField, lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Ink),
                textStyle = RoleNameStyle.copy(color = Ink, textAlign = TextAlign.Center),
                decorator = { input ->
                    Box(contentAlignment = Alignment.Center) {
                        if (role.title.isEmpty()) Text("角色名称", color = Muted, fontSize = RoleNameHintSize)
                        input()
                    }
                })
            if (hasScripts) {
                val allowed = if (importing) draft.allowCardScripts ?: true else state.plugins.cardPermission(role.id)
                SwitchRow("启用酒馆助手脚本", allowed) { enabled ->
                    if (importing) change { it.copy(allowCardScripts = enabled) }
                    else state.plugins.allowCardScripts(role.id, enabled)
                }
                Text("包含 ${role.tavernScripts.size} 个脚本，可自动修改和发送消息、调用模型，可能产生费用。", style = NoteTextStyle)
            }
            if (editing && (nameTaken || name.isEmpty())) Text(if (nameTaken) "已有同名角色" else "请填写角色名称", Modifier.align(Alignment.CenterHorizontally),
                color = MaterialTheme.colorScheme.error)
            Text(role.bio.ifBlank { "添加角色描述" },
                Modifier.fillMaxWidth().clickable {
                    field = TextFieldDraft("角色描述", role.bio) { change { d -> d.copy(role = d.role.copy(bio = it)) } }
                }.padding(vertical = RowPadding), textAlign = TextAlign.Center, color = Muted, lineHeight = SectionTextStyle.lineHeight,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            val editOpening = { field = TextFieldDraft("开场白", role.opening) { change { d -> d.withOpening(it) } } }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("开场白", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                OpeningPicker(role.openings, role.defaultOpening, { index ->
                    state.characterDraft = draft.copy(role = role.copy(defaultOpening = index))
                }, add = { state.characterDraft = draft.addOpening() },
                    remove = { state.characterDraft = draft.removeOpening(it) })
                IconButton(editOpening) { Glyph(AppIcons.Expand, "编辑开场白", IconSizes.Medium) }
            }
            Text(role.opening.ifBlank { "写下第一句对话" },
                Modifier.fillMaxWidth().heightIn(min = 85.dp).clickable(onClick = editOpening).padding(vertical = 10.dp),
                maxLines = 5, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.merge(ReadingTextStyle),
                color = if (role.opening.isBlank()) Muted else Ink)
            HorizontalDivider()
            SettingHeader(expanded) { expanded = !expanded }
            Expandable(expanded) {
                val fields = listOf(
                    TextFieldDraft("性格", role.personality) { change { d -> d.copy(role = d.role.copy(personality = it)) } },
                    TextFieldDraft("场景", role.scenario) { change { d -> d.copy(role = d.role.copy(scenario = it)) } },
                    TextFieldDraft("示例对话", role.examples) { change { d -> d.copy(role = d.role.copy(examples = it)) } },
                    TextFieldDraft("MVU 位置路径", role.locationPath.joinToString("/")) { value ->
                        val path = value.split('/').map { it.trim() }.filter { it.isNotEmpty() }
                        change { it.copy(role = it.role.withLocationPath(path)) }
                    },
                    TextFieldDraft("MVU 物品路径", role.inventoryPath.joinToString("/"), "例如 主角/行囊，留空使用物品记忆") { value ->
                        val path = value.split('/').map { it.trim() }.filter { it.isNotEmpty() }
                        change { it.copy(role = it.role.withInventoryPath(path)) }
                    }
                )
                for (item in fields) {
                    Row(Modifier.fillMaxWidth().clickable { field = item }.padding(vertical = RowPadding),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, fontWeight = Title)
                        Text(item.value.ifBlank { "添加" }, Modifier.weight(1f).padding(horizontal = 14.dp),
                            color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph(AppIcons.Expand, size = IconSizes.Compact)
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
    DetailOverlay(Unit.takeIf { makingCard }) {
        CardConversation(state, draft, editing, close = { makingCard = false }) { dialogue, selected ->
            change { dialogue.applyTo(it, selected) }
            makingCard = false
        }
    }
    DetailOverlay(Unit.takeIf { scripts }) {
        DetailPage("角色正则", { scripts = false }) {
            ScriptShelf(role.title.ifBlank { "角色正则" }, role.scripts) {
                state.characterDraft = draft.copy(role = role.copy(scripts = it))
            }
        }
    }
    DetailOverlay(field) { item ->
        if (saver == null) FullTextEditor(item) { field = null }
        else {
            var text by remember { mutableStateOf(item.value) }
            AutoTextEditor(item.title, text, { text = it; item.apply(it) }, { saver.flush { field = null } }, item.hint) {
                saver.Status(state.library.drafts(role.id).name != null)
            }
        }
    }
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
    AutoTextEditor(field.title, text, { text = it }, close, field.hint) {
        TextButton({ field.apply(text); close() }) { Text("完成", fontSize = RowTextStyle.fontSize) }
    }
}

@Composable
internal fun AutoTextEditor(
    title: String, text: String, change: (String) -> Unit, close: () -> Unit, hint: String = "", actions: @Composable () -> Unit
) {
    val focus = remember { FocusRequester() }
    DetailPage("编辑$title", close, actions, titleInset = TouchTarget) {
        val body = rememberInputState(text, change = change)
        BasicTextField(body.state, Modifier.fillMaxSize().padding(vertical = Spacing.Lg.size).inputBackground()
            .padding(Spacing.Lg.size).focusRequester(focus)
            .semantics { contentDescription = title },
            inputTransformation = body, cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle, decorator = { input ->
                Box {
                    if (text.isEmpty() && hint.isNotEmpty()) Text(hint, style = EditorTextStyle, color = Muted)
                    input()
                }
            })
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
