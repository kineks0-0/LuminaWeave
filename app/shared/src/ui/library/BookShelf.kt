package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.platform.rememberJsonSaver
import io.github.kineks0_0.luminaweave.data.local.exportJson
import io.github.kineks0_0.luminaweave.data.local.StoredList
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

@Composable
internal fun BookEditor(state: AppState, original: WorldBook?, close: () -> Unit) {
    val library = state.library
    var book by remember { mutableStateOf(original ?: WorldBook(Uuid.random().toString(), "")) }
    val linked = remember { library.owners(book.id) }
    var owners by remember { mutableStateOf(linked) }
    val firstOwner = linked.firstOrNull { it in owners } ?: owners.firstOrNull()
    var global by remember { mutableStateOf(book.id in library.globalBooks) }
    val name = book.title.trim()
    val duplicate = library.suggestName(Kind.Book, name, book.id) != name
    val scope = rememberCoroutineScope()
    val importing = original != null && library.items.none { it.id == original.id }
    CardSheet(if (importing) "导入世界书" else if (original == null) "新建世界书" else "编辑世界书", close, {
        TextButton({
            scope.launch {
                if (state.saveBook(book.copy(title = name), owners, global)) {
                    state.bookId = book.id
                    close()
                }
            }
        }, enabled = name.isNotBlank() && !duplicate && !state.saving) { Text("保存") }
    }) {
        ProfileFields("书名", book.title, book.cover, { book = book.copy(title = it) },
            { book = book.copy(cover = it) }, firstOwner?.let(library::role))
        if (importing) Text("${book.entries.size} 个条目 · ${book.entries.count { !it.enabled || it.unsupported != null }} 个停用", style = NoteTextStyle)
        if (duplicate) Text("已有同名世界书", color = MaterialTheme.colorScheme.error)
        CheckRow("全局启用", global) { global = it }
        Text("关联角色", Modifier.padding(vertical = RowPadding), fontWeight = Title)
        for (role in library.roles) CheckRow(role.title, role.id in owners) { checked ->
            owners = if (checked) owners + role.id else owners - role.id
        }
        if (state.storageFailed) Text("保存失败，请检查本地存储", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun BookPage(state: AppState, id: String) {
    val library = state.library
    val item = library.items.firstOrNull { it.id == id } ?: return
    val book = library.book(item)
    val ready by produceState(false, book) {
        withContext(Dispatchers.IO) { book.entries.firstOrNull() }
        value = true
    }
    if (!ready) return
    var editing by remember { mutableStateOf(false) }
    var search by remember(id) { mutableStateOf(false) }
    var query by remember(id) { mutableStateOf("") }
    var selected by remember(id) { mutableStateOf<Int?>(null) }
    val scroll = key(id, query) { rememberLazyListState() }
    var failed by remember { mutableStateOf(false) }
    val export = rememberJsonSaver { failed = true }
    DetailPage("世界书详情", { state.bookId = null }, {
        Row {
            TextButton({ failed = false; export(book.title, book.exportJson()) }) { Text("导出") }
            IconButton({ editing = true }) { Glyph(AppIcons.Edit, "编辑世界书") }
        }
    }) {
        if (failed) Text("导出失败", color = MaterialTheme.colorScheme.error)
        val ownerIds = library.owners(id)
        LibraryCover(book.title, book.cover, Modifier.fillMaxWidth().aspectRatio(3f).clip(RoundedCornerShape(CoverRadius)),
            ownerIds.firstOrNull()?.let(library::role))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            MenuTitle(book.title, "切换世界书", PanelTitleStyle) {
                for (other in library.items.filter { it.kind == Kind.Book }) {
                    Option(other.title, other.id == id) { state.bookId = other.id }
                }
            }
            IconButton({ search = !search; query = "" }) { Glyph(AppIcons.Search, "查找条目") }
            IconButton({ selected = book.entries.size }) { Glyph(AppIcons.Plus, "新增条目") }
        }
        val owners = buildList {
            if (id in library.globalBooks) add("全局")
            ownerIds.mapNotNullTo(this) { library.name(it) }
        }
        Row(Modifier.fillMaxWidth().clickable { editing = true }.padding(vertical = RowPadding),
            verticalAlignment = Alignment.CenterVertically) {
            Text(owners.joinToString("、").ifEmpty { "关联角色" }, Modifier.weight(1f),
                color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Glyph(AppIcons.ChevronRight, size = 18)
        }
        if (search) SearchRow("搜索名称、正文或关键词", query, { query = it })
        val results = remember(book, query) {
            book.entries.withIndex().filter { (_, entry) ->
                query.isBlank() || entry.title.contains(query, true) || entry.text.contains(query, true) ||
                    entry.keys.any { it.contains(query, true) } || entry.secondaryKeys.any { it.contains(query, true) }
            }
        }
        if (results.isEmpty()) Text(if (query.isBlank()) "暂无条目" else "没有找到条目", color = Muted)
        LazyColumn(state = scroll) {
            items(results, key = { it.index }) { (index, entry) ->
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().clickable { selected = index }.padding(vertical = 15.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.title, Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (entry.unsupported != null) LockedSwitch(entry.enabled)
                        val placement = entry.placement
                        if (entry.unsupported == null && placement.isNotEmpty()) Text(placement, color = Muted, fontSize = NoteTextStyle.fontSize)
                    }
                    Text(entry.text, Modifier.padding(vertical = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val disabled = if (!entry.enabled || entry.unsupported != null) "已停用 · " else ""
                    Text(disabled + entry.trigger, color = Muted, maxLines = if (entry.unsupported == null) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis, fontSize = NoteTextStyle.fontSize)
                }
            }
        }
    }
    DetailOverlay(selected) { index -> EntryEditor(state, book, index) { selected = null } }
    if (editing) BookEditor(state, book) { editing = false }
}
