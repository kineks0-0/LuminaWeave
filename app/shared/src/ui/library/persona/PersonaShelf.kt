package io.github.kineks0_0.luminaweave.ui.library.persona

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.GridSwitch
import io.github.kineks0_0.luminaweave.ui.components.LibraryCover
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.library.components.FullTextEditor
import io.github.kineks0_0.luminaweave.ui.library.components.LinkedBooks
import io.github.kineks0_0.luminaweave.ui.library.components.ProfileFields
import io.github.kineks0_0.luminaweave.ui.library.components.TextFieldDraft
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun PersonaShelf(
    main: Persona?, others: List<Persona>, previews: Map<String, String?>, edit: (Persona) -> Unit, menu: @Composable (LibraryItem) -> Unit
) {
    if (main == null && others.isEmpty()) {
        Text("暂无身份", Modifier.padding(vertical = RowPadding), color = Muted)
        return
    }
    var grid by rememberSaveable { mutableStateOf(false) }
    LazyVerticalGrid(GridCells.Fixed(if (grid) 2 else 1), horizontalArrangement = Arrangement.spacedBy(GridGap),
        verticalArrangement = Arrangement.spacedBy(GridGap), contentPadding = PaddingValues(vertical = 10.dp)) {
        if (main != null) item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("新会话默认身份", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                    menu(main.item)
                }
                Column(Modifier.fillMaxWidth().clickable { edit(main) }) {
                    LibraryCover(main.name, main.avatar, Modifier.fillMaxWidth().aspectRatio(2.5f).clip(RoundedCornerShape(CoverRadius)))
                    PersonaName(main, previews[main.id], Modifier.padding(top = 8.dp))
                }
            }
        }
        if (others.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("其他身份", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                GridSwitch(grid, Modifier.offset(x = ActionInset)) { grid = !grid }
            }
        }
        items(others, key = { it.id }) { profile ->
            Column(Modifier.animateItem().fillMaxWidth().clickable { edit(profile) }) {
                if (grid) LibraryCover(profile.name, profile.avatar,
                    Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(GridCardRadius)))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!grid) LibraryCover(profile.name, profile.avatar, Modifier.size(64.dp).clip(CircleShape))
                    PersonaName(profile, previews[profile.id], Modifier.weight(1f).padding(start = if (grid) 4.dp else IconGap), !grid)
                    menu(profile.item)
                }
            }
        }
    }
}

@Composable
private fun PersonaName(profile: Persona, preview: String?, modifier: Modifier, showBio: Boolean = true) {
    Column(modifier) {
        Text(profile.name, style = RowTextStyle, fontWeight = Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val bio = preview ?: profile.bioPreview
        if (showBio && bio.isNotBlank()) Text(bio, color = Muted, maxLines = 2,
            overflow = TextOverflow.Ellipsis, fontSize = SectionTextStyle.fontSize)
    }
}

@Composable
internal fun PersonaEditor(state: AppState, original: Persona, close: () -> Unit) {
    val library = state.library
    val isDefault = library.defaultPersona == original.id
    var profile by remember { mutableStateOf(original) }
    var books by remember { mutableStateOf(library.personaBooks[original.id].orEmpty()) }
    var useDefault by remember { mutableStateOf(isDefault) }
    var fullScreen by remember { mutableStateOf(false) }
    val name = profile.name.trim()
    val duplicate = library.suggestName(Kind.Persona, name, original.id) != name
    val scope = rememberCoroutineScope()
    CardSheet(if (original.id in library.profiles) "编辑身份" else "新建身份", close, {
        TextButton({
            scope.launch { if (state.savePersona(profile.copy(name = name), useDefault, books)) close() }
        }, enabled = name.isNotEmpty() && !duplicate && !state.saving) { Text("保存") }
    }) {
        ProfileFields("名称", profile.name, profile.avatar, { profile = profile.copy(name = it) },
            { profile = profile.copy(avatar = it) }, avatar = true)
        if (duplicate) Text("已有同名身份", color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("身份描述", Modifier.weight(1f), fontWeight = Title)
            IconButton({ fullScreen = true }) { Glyph(AppIcons.Expand, "全屏编辑身份描述", 19) }
        }
        AppTextField(profile.bio, { profile = profile.copy(bio = it) }, Modifier.fillMaxWidth(),
            minLines = 3, maxLines = 6)
        LinkedBooks(library, books) { books = it }
        if (!isDefault) CheckRow("设为新会话默认身份", useDefault) { useDefault = it }
        if (state.storageFailed) Text("保存失败，请检查本地存储", color = MaterialTheme.colorScheme.error)
    }
    if (fullScreen) {
        val finish = { fullScreen = false }
        Dialog(finish, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            FullTextEditor(TextFieldDraft("身份描述", profile.bio) { profile = profile.copy(bio = it) }, finish)
        }
    }
}
