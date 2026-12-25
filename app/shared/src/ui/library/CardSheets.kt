package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.ui.components.UnsupportedRow
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.LibraryCover
import io.github.kineks0_0.luminaweave.ui.components.rememberCoverPicker
import io.github.kineks0_0.luminaweave.ui.components.rememberAvatarPicker
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CardSheet(
    title: String, close: () -> Unit, action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = SheetInset, vertical = RowPadding)) {
            Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(title, Modifier.align(Alignment.Center), style = LocalTextStyle.current.merge(SheetTitleStyle))
                Box(Modifier.align(Alignment.CenterEnd)) { action() }
            }
            content()
        }
    }
}

@Composable
internal fun ProfileFields(
    label: String, name: String, image: LibraryImage?, rename: (String) -> Unit, pick: (LibraryImage) -> Unit,
    fallbackRole: Role? = null, avatar: Boolean = false
) {
    var failed by remember { mutableStateOf(false) }
    val onImage: (LibraryImage?) -> Unit = { data ->
        failed = data == null
        if (data != null) pick(data)
    }
    val choose = if (avatar) rememberAvatarPicker(onImage) else rememberCoverPicker(onImage)
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(84.dp).clickable(onClick = choose)) {
            LibraryCover(name, image, Modifier.fillMaxSize().clip(CircleShape), fallbackRole)
            Box(Modifier.align(Alignment.BottomEnd).background(PageSurface, CircleShape).padding(5.dp)) {
                Glyph(AppIcons.Camera, "选择图片", 18)
            }
        }
        AppTextField(name, rename, Modifier.weight(1f).padding(start = 16.dp), singleLine = true,
            label = { Text(label) })
    }
    if (failed) Text("无法读取图片，请重新选择", color = MaterialTheme.colorScheme.error)
}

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
internal fun LinkedBooks(library: LibraryData, linked: List<String>, change: (List<String>) -> Unit) {
    var showLinks by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { showLinks = true }.padding(vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(AppIcons.Book, size = 20)
        Text("关联世界书", Modifier.padding(start = IconGap), fontWeight = Title)
        Text(linked.mapNotNull { library.name(it) }.joinToString("、"),
            Modifier.weight(1f).padding(horizontal = 10.dp), color = Muted)
        Glyph(AppIcons.Plus, size = 20)
    }
    if (showLinks) BookLinkSheet("关联世界书", library, linked, { showLinks = false }, change)
}

@Composable
internal fun BookLinkSheet(
    title: String, library: LibraryData, linked: List<String>, close: () -> Unit, change: (List<String>) -> Unit
) {
    CardSheet(title, close) {
        val choices = library.items.filter { it.kind == Kind.Book }
        if (choices.isEmpty()) Text("暂无世界书", color = Muted)
        for (item in choices) CheckRow(item.title, item.id in linked) { checked ->
            change(if (checked) linked + item.id else linked - item.id)
        }
        TextButton(close, Modifier.align(Alignment.End)) { Text("完成") }
    }
}

@Composable
internal fun DuplicateNames(
    library: LibraryData, draft: CharacterDraft, startChat: Boolean,
    close: () -> Unit, save: (CharacterDraft) -> Unit
) {
    val role = draft.role
    val previous = if (role.originalJson == null) null else library.roles.firstOrNull {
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
