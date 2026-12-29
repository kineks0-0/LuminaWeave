package io.github.kineks0_0.luminaweave.ui.library.worldbook

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.BookRow
import io.github.kineks0_0.luminaweave.data.local.library.StoredList
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.components.ProfileFields
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch

@Composable
internal fun BookShelf(
    rows: List<BookRow>, query: String, search: (String) -> Unit, open: (String) -> Unit,
    menu: @Composable (LibraryItem) -> Unit
) {
    SearchRow("搜索世界书", query, search)
    if (rows.isEmpty()) Text(if (query.isBlank()) "暂无世界书" else "没有找到世界书", Modifier.padding(vertical = RowPadding), color = Muted)
    LazyColumn {
        items(rows, key = { it.item.id }) { row ->
            val item = row.item
            Row(Modifier.fillMaxWidth().clickable { open(item.id) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                LibraryCover(item.title, row.book?.cover, Modifier.size(74.dp).clip(RoundedCornerShape(CompactCardRadius)), row.firstOwner)
                Column(Modifier.weight(1f).padding(start = IconGap)) {
                    Text(item.title, style = RowTextStyle, fontWeight = Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val scope = if (row.global) " · 全局" else ""
                    val entries = row.book?.entries
                    val count = if (entries is StoredList) entries.knownSize else entries?.size
                    val prefix = count?.let { "$it 个条目 · " }.orEmpty()
                    Text("$prefix${row.owners} 个角色$scope",
                        Modifier.padding(top = 6.dp), color = Muted, fontSize = SectionTextStyle.fontSize)
                }
                menu(item)
            }
        }
    }
}

private data class BookChanges(val book: WorldBook, val owners: Set<String>, val global: Boolean)

@Composable
internal fun BookEditor(state: AppState, original: WorldBook?, close: () -> Unit) {
    val library = state.library
    val editing = remember { original != null && library.items.any { it.id == original.id } }
    var book by remember {
        val draft = original?.let { library.drafts(it.id).name }
        mutableStateOf(when {
            original == null -> WorldBook(Uuid.random().toString(), "")
            draft != null -> original.copy(title = draft)
            else -> original
        })
    }
    val linked = remember { library.owners(book.id) }
    var owners by remember { mutableStateOf(linked) }
    val firstOwner = linked.firstOrNull { it in owners } ?: owners.firstOrNull()
    var global by remember { mutableStateOf(book.id in library.globalBooks) }
    val name = book.title.trim()
    val duplicate = library.suggestName(Kind.Book, name, book.id) != name
    val scope = rememberCoroutineScope()
    val importing = original != null && library.items.none { it.id == original.id }
    val fields: @Composable ColumnScope.() -> Unit = {
        ProfileFields("书名", book.title, book.cover, { book = book.copy(title = it) },
            { book = book.copy(cover = it) }, firstOwner?.let(library::role))
        if (importing) Text("${book.entries.size} 个条目 · ${book.entries.count { !it.enabled || it.unsupported != null }} 个停用", style = NoteTextStyle)
        if (duplicate || editing && name.isEmpty()) Text(if (duplicate) "已有同名世界书" else "请填写书名", color = MaterialTheme.colorScheme.error)
        CheckRow("全局启用", global) { global = it }
        Text("关联角色", Modifier.padding(vertical = RowPadding), fontWeight = Title)
        for (role in library.roles) CheckRow(role.title, role.id in owners) { checked ->
            owners = if (checked) owners + role.id else owners - role.id
        }
        if (state.storageFailed) Text("保存失败，请检查本地存储", color = MaterialTheme.colorScheme.error)
    }
    if (editing) {
        val saver = rememberAutoSave({ BookChanges(book, owners, global) }) { value ->
            val latest = library.book(book.id)
            val proposed = value.book.title.trim()
            val invalid = proposed.isEmpty() || library.suggestName(Kind.Book, proposed, book.id) != proposed
            state.saveBook(latest.copy(title = if (invalid) latest.title else proposed, cover = value.book.cover),
                value.owners, value.global, library.drafts(book.id).copy(name = value.book.title.takeIf { invalid }))
        }
        DetailPage("编辑世界书", { saver.flush(close) }, { saver.Status(library.drafts(book.id).name != null) }) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = fields)
        }
        return
    }
    CardSheet(if (importing) "导入世界书" else "新建世界书", close, {
        TextButton({
            scope.launch {
                if (state.saveBook(book.copy(title = name), owners, global)) {
                    state.bookId = book.id
                    close()
                }
            }
        }, enabled = name.isNotBlank() && !duplicate && !state.saving) { Text("保存") }
    }, content = fields)
}
