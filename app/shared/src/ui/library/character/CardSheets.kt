package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.components.UnsupportedRow
import io.github.kineks0_0.luminaweave.ui.library.components.LinkedBooks
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun BookLinks(state: AppState, draft: CharacterDraft) {
    var showEntries by remember { mutableStateOf(false) }
    val book = draft.bundledBook
    draft.importWarning?.let { Text(it, Modifier.padding(vertical = 10.dp), color = Muted) }
    if (book != null) {
        val change: (Boolean) -> Unit = { state.characterDraft = draft.copy(includeBook = it) }
        Row(Modifier.fillMaxWidth().clickable { showEntries = true }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Book, size = 20)
            Column(Modifier.weight(1f).padding(start = IconGap)) {
                Text(book.title, fontWeight = Title)
                val disabled = book.entries.count { it.unsupported != null }
                val summary = if (disabled == 0) "" else " · ${disabled} 条不支持"
                Text("${book.entries.size} 条目$summary", color = Muted, fontSize = NoteTextStyle.fontSize)
            }
            Glyph(AppIcons.ChevronRight, size = 19)
        }
        CheckRow("一并导入并关联", draft.includeBook, change)
        if (showEntries) CardSheet(book.title, { showEntries = false }) {
            for (entry in book.entries) {
                if (entry.unsupported != null) {
                    UnsupportedRow(entry.title, entry.unsupported, entry.enabled)
                    continue
                }
                val rule = when {
                    !entry.enabled -> "已停用"
                    else -> listOf(entry.trigger, entry.placement).filter { it.isNotEmpty() }.joinToString(" · ")
                }
                Text(entry.title, Modifier.padding(top = 12.dp), fontWeight = Title)
                Text(rule, Modifier.padding(top = 4.dp, bottom = 10.dp), color = Muted, fontSize = SectionTextStyle.fontSize)
            }
            HorizontalDivider()
            CheckRow("一并导入并关联", draft.includeBook, change)
        }
    }
    LinkedBooks(state.library, draft.linkedBooks) { state.characterDraft = draft.copy(linkedBooks = it) }
}

@Composable
internal fun DuplicateNames(
    library: LibraryData, draft: CharacterDraft, startChat: Boolean,
    close: () -> Unit, save: (CharacterDraft) -> Unit
) {
    val role = draft.role
    val previous = if (!draft.fromCard) null else library.roles.firstOrNull {
        it.id != role.id && it.title == role.title.trim()
    }
    var overwrite by remember { mutableStateOf<Boolean?>(null) }
    var include by remember { mutableStateOf(draft.includeBook) }
    var linked by remember { mutableStateOf(draft.linkedBooks) }
    val updating = overwrite == true
    val book = if (updating) draft.bundledBook?.takeIf { include } else draft.book
    val suggestedRole = library.suggestName(Kind.Character, role.title.trim(), role.id)
    val suggestedBook = book?.let { library.suggestName(Kind.Book, it.title) }
    var roleName by remember { mutableStateOf(suggestedRole) }
    var bookName by remember(suggestedBook) { mutableStateOf(suggestedBook.orEmpty()) }
    val validRole = roleName.isNotBlank() && library.suggestName(Kind.Character, roleName.trim(), role.id) == roleName.trim()
    val validBook = book == null || (bookName.isNotBlank() && library.suggestName(Kind.Book, bookName.trim()) == bookName.trim())
    val title = when (overwrite) {
        true -> "覆盖更新"
        false -> "重复导入"
        null -> "已有同名内容"
    }
    CardSheet(title, close) {
        if (previous != null && overwrite == null) {
            Text("已有角色「${previous.title}」", Modifier.padding(vertical = RowPadding))
            PrimaryButton({ overwrite = true }, Modifier.fillMaxWidth()) { Text("覆盖更新") }
            TextButton({ overwrite = false }, Modifier.fillMaxWidth()) { Text("重复导入") }
            return@CardSheet
        }
        if (updating && previous != null) {
            Text("更新「${previous.title}」的角色资料、开场白和正则，保留聊天记录。", Modifier.padding(vertical = RowPadding), color = Muted)
            draft.bundledBook?.let { CheckRow("随卡世界书 · ${it.title}", include) { value -> include = value } }
            val choices = library.books.filter { it.first.id == previous.id }.map { it.second }.toSet() + draft.linkedBooks
            if (choices.isNotEmpty()) Text("关联已有世界书", fontWeight = Title)
            for (id in choices) CheckRow(library.name(id).orEmpty(), id in linked) { checked ->
                linked = if (checked) linked + id else linked - id
            }
        } else if (suggestedRole != role.title.trim()) {
            AppTextField(roleName, { roleName = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
                label = { Text("角色") }, singleLine = true, isError = !validRole)
        }
        if (book != null && suggestedBook != book.title) {
            AppTextField(bookName, { bookName = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
                label = { Text("世界书") }, singleLine = true, isError = !validBook)
        }
        if (!updating) Text("原有资料和关联将保留", Modifier.padding(vertical = 14.dp), color = Muted)
        PrimaryButton({
            val resolved = draft.copy(bundledBook = book?.copy(title = bookName.trim()))
            if (updating && previous != null) {
                save(resolved.copy(linkedBooks = linked, includeBook = include).overwrite(previous))
            } else save(resolved.copy(role = role.copy(title = roleName.trim())))
        }, Modifier.fillMaxWidth().height(54.dp), enabled = (updating || validRole) && validBook) {
            val action = if (updating) "确认覆盖" else "另存"
            Text(if (startChat) "${action}并开始会话" else action, fontSize = RowTextStyle.fontSize)
        }
    }
}

@Composable
internal fun CharacterImportError(state: AppState) {
    state.importError?.let { error ->
        val close = { state.importError = null }
        PanelDialog(onDismissRequest = close,
            title = { Text("无法导入角色卡") },
            text = { Text(error.message.orEmpty()) },
            confirmButton = {
                error.plainPng?.let { image ->
                    TextButton({
                        val draft = CharacterDraft()
                        state.characterDraft = draft.copy(role = draft.role.copy(avatar = LibraryImage.Bytes(image)))
                        close()
                    }) { Text("用作头像") }
                } ?: TextButton(close) { Text("知道了") }
            },
            dismissButton = { if (error.plainPng != null) TextButton(close) { Text("取消") } })
    }
}
