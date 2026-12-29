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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.exchange.exportJson
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.platform.rememberJsonSaver
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.components.DetailHeader
import io.github.kineks0_0.luminaweave.ui.library.worldbook.BookEditor
import io.github.kineks0_0.luminaweave.ui.library.worldbook.EntryContent
import io.github.kineks0_0.luminaweave.ui.library.worldbook.EntryEditor
import io.github.kineks0_0.luminaweave.ui.library.worldbook.EntryRow
import io.github.kineks0_0.luminaweave.ui.library.worldbook.matchesSearch
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BookPage(state: AppState, initialId: String, closeDrawer: () -> Unit, back: () -> Unit) {
    var id by remember(initialId) { mutableStateOf(initialId) }
    key(id) { BookDetail(state, id, closeDrawer, back) { id = it } }
}

@Composable
private fun BookDetail(state: AppState, id: String, closeDrawer: () -> Unit, back: () -> Unit, switch: (String) -> Unit) {
    val library = state.library
    val item = library.items.firstOrNull { it.id == id } ?: return
    val book = library.book(item)
    val ready by produceState(false, id) {
        withContext(Dispatchers.IO) { book.entries.firstOrNull() }
        value = true
    }
    val pager = rememberTabPagerState(2)
    val header = remember { DetailHeader() }
    var editing by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Int?>(null) }
    var reading by remember { mutableStateOf<Int?>(null) }
    var linkedRole by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf<Int?>(null) }
    val scroll = key(query) { rememberLazyListState() }
    val revealMotion = motionTween<Float>(TransitionMillis)
    LaunchedEffect(expanded) {
        expanded?.let { scroll.revealExpansion(it, revealMotion, header.visibleHeight, header::collapseBy) }
    }
    val rolesScroll = rememberLazyListState()
    var error by remember { mutableStateOf<String?>(null) }
    val export = rememberJsonSaver { error = "导出失败" }
    val drafts = library.drafts(id).entries
    val ownerIds = library.owners(id)
    DetailPage(if (header.collapsed) book.title else "世界书详情", back, {
        Row {
            IconButton({ error = null; export(book.title, book.exportJson()) }, enabled = ready) {
                Glyph(AppIcons.Export, "导出世界书", tint = LocalContentColor.current)
            }
            IconButton({ editing = true }, enabled = ready && !state.saving) {
                Glyph(AppIcons.Edit, "编辑世界书", tint = LocalContentColor.current)
            }
        }
    }, contentInset = 0.dp, titleInset = TouchTarget * 2) {
        Column(Modifier.fillMaxSize().nestedScroll(header)) {
            header.Cover {
                LibraryCover(book.title, book.cover, Modifier.fillMaxWidth().aspectRatio(3f).clip(RoundedCornerShape(CoverRadius)),
                    ownerIds.firstOrNull()?.let(library::role))
                Row(Modifier.fillMaxWidth().padding(top = Spacing.Xs.size), verticalAlignment = Alignment.CenterVertically) {
                    MenuTitle(book.title, "切换世界书", PanelTitleStyle, contentPadding = PaddingValues(top = Spacing.Sm.size)) {
                        for (other in library.items.filter { it.kind == Kind.Book }) {
                            Option(other.title, other.id == id) { switch(other.id) }
                        }
                    }
                    if (library.drafts(id).name != null) Text("有草稿", style = NoteTextStyle, color = Muted)
                }
            }
            UnderlineTabs(listOf("条目", "关联角色"), pager, edgePadding = PageInset, fixed = true) {
                if (pager.currentPage == 0) {
                    IconButton({ search = !search; query = "" }) {
                        if (search) Glyph(AppIcons.Close, "退出搜索")
                        else Glyph(AppIcons.Search, "查找条目", IconSizes.Medium)
                    }
                    IconButton({ selected = maxOf(book.entries.size, (drafts.keys.maxOrNull() ?: -1) + 1) },
                        enabled = ready && !state.saving) {
                        Glyph(AppIcons.Plus, "新增条目")
                    }
                }
            }
            error?.let { Text(it, Modifier.padding(horizontal = PageInset), color = MaterialTheme.colorScheme.error) }
            if (!ready) return@Column
            val entries = remember(book, drafts) {
                val new = drafts.filterKeys { it >= book.entries.size }.toSortedMap()
                if (new.isEmpty()) book.entries else book.entries + new.values.map { it.value.copy(enabled = false) }
            }
            val results = remember(entries, query) {
                entries.withIndex().filter { it.value.matchesSearch(query) }
            }
            TabPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                val pageContent = Modifier.fillMaxSize().padding(horizontal = PageInset)
                if (page == 0) Column(pageContent) {
                    if (search) SearchRow("搜索名称、正文或关键词", query, { query = it })
                    LazyColumn(Modifier.fillMaxSize(), state = scroll) {
                        if (results.isEmpty()) item {
                            Text(if (query.isBlank()) "暂无条目" else "没有找到条目", Modifier.padding(vertical = RowPadding), color = Muted)
                        }
                        items(results, key = { it.index }) { (index, entry) ->
                            if (search || index != results.first().index) HorizontalDivider()
                            EntryRow(entry, query, index in drafts, index == expanded,
                                canToggle = index < book.entries.size && !state.saving,
                                expand = { expanded = index.takeUnless { it == expanded } },
                                edit = { selected = index }, read = { reading = index },
                                toggle = { enabled ->
                                    val issue = if (enabled) EntryDraft(entry.copy(enabled = true)).issue else null
                                    if (issue != null) error = "无法启用，${issue.label}"
                                    else state.viewModelScope.launch {
                                        error = if (state.toggleEntry(id, index, enabled)) null else "保存失败，请重试"
                                    }
                                })
                        }
                    }
                } else LazyColumn(pageContent, state = rolesScroll) {
                    if (id in library.globalBooks) item { Text("全局启用", Modifier.padding(vertical = RowPadding), color = Muted) }
                    if (ownerIds.isEmpty()) item { Text("暂无关联角色", Modifier.padding(vertical = RowPadding), color = Muted) }
                    items(ownerIds.toList(), key = { it }) { owner ->
                        PanelRow(AppIcons.User, library.name(owner).orEmpty()) { linkedRole = owner }
                    }
                }
            }
        }
    }
    DetailOverlay(reading) { index ->
        (book.entries.getOrNull(index) ?: drafts[index]?.value)?.let { entry ->
            DetailPage(entry.title, { reading = null }, {
                IconButton({ selected = index }) { Glyph(AppIcons.Edit, "编辑条目") }
            }) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text(entry.title, style = SubheadingStyle)
                    EntryContent(entry)
                }
            }
        }
    }
    DetailOverlay(selected) { initial ->
        EntryEditor(state, book, initial, { selected = null; error = null }, moved = { from, to ->
            fun shifted(index: Int) = when (index) {
                from -> to
                in to until from -> index + 1
                else -> index
            }
            expanded = expanded?.let(::shifted)
            reading = reading?.let(::shifted)
        }) { index ->
            expanded = expanded?.takeUnless { it == index }?.let { if (it > index) it - 1 else it }
            selected = null
            reading = null
        }
    }
    DetailOverlay(Unit.takeIf { editing }) { BookEditor(state, book) { editing = false } }
    DetailOverlay(linkedRole) { owner ->
        RolePanel(state, closeDrawer, library.role(owner), { linkedRole = null }, { linkedRole = it.id })
    }
}
