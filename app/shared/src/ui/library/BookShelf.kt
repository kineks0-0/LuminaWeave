package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.BookRow
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.platform.rememberJsonSaver
import io.github.kineks0_0.luminaweave.data.local.exportJson
import io.github.kineks0_0.luminaweave.data.local.StoredList
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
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

@Composable
internal fun BookPage(state: AppState, initialId: String, closeDrawer: () -> Unit, back: () -> Unit) {
    var id by remember(initialId) { mutableStateOf(initialId) }
    key(id) { BookDetail(state, id, closeDrawer, back) { id = it } }
}

private data class EntryAnchor(val index: Int, val collapsedHeight: Int)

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
    var anchor by remember(scroll) { mutableStateOf<EntryAnchor?>(null) }
    val revealMotion = motionTween<Float>(TransitionMillis)
    LaunchedEffect(scroll, anchor, expanded) {
        val index = anchor?.index ?: return@LaunchedEffect
        if (index != expanded) return@LaunchedEffect
        fun offset() = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == index }?.offset
        val start = offset() ?: return@LaunchedEffect
        scroll.scroll {
            coroutineScope {
                launch { header.collapse(revealMotion) }
                // 上一条可能正在收起，每帧按当前标题的位置修正滚动距离。
                animate(start.toFloat(), 0f, animationSpec = revealMotion) { target, _ ->
                    offset()?.let { scrollBy(it - target) }
                }
            }
        }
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
                                expand = {
                                    if (expanded == index) expanded = null else {
                                        val row = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == index }
                                        anchor = row?.let { EntryAnchor(index, it.size) }
                                        expanded = index
                                    }
                                },
                                edit = { selected = index }, read = { reading = index },
                                toggle = { enabled ->
                                    val issue = if (enabled) EntryDraft(entry.copy(enabled = true)).issue else null
                                    if (issue != null) error = "无法启用，${issue.label}"
                                    else state.viewModelScope.launch {
                                        error = if (state.toggleEntry(id, index, enabled)) null else "保存失败，请重试"
                                    }
                                })
                        }
                        anchor?.let { top ->
                            item {
                                // 收起时预留折叠后的高度，避免列表末尾把标题推离顶部。
                                val gap by remember(scroll, top, results) {
                                    derivedStateOf {
                                        val layout = scroll.layoutInfo
                                        val row = layout.visibleItemsInfo.firstOrNull { it.key == top.index }
                                        val last = layout.visibleItemsInfo.lastOrNull { it.key == results.lastOrNull()?.index }
                                        if (row == null || last == null) return@derivedStateOf 0
                                        val below = last.offset + last.size - row.offset - row.size
                                        val height = if (expanded == top.index) row.size else top.collapsedHeight
                                        (layout.viewportSize.height - below - height).coerceAtLeast(0)
                                    }
                                }
                                Spacer(Modifier.height(with(LocalDensity.current) { gap.toDp() }))
                            }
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
            anchor = null
        }) { index ->
            anchor = null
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

internal fun WorldEntry.matchesSearch(query: String) = query.isBlank() || title.contains(query, true) ||
    text.contains(query, true) || keys.any { it.contains(query, true) } || secondaryKeys.any { it.contains(query, true) }

private fun WorldEntry.preview(query: String): String {
    val hit = if (query.isBlank()) 0 else text.indexOf(query, ignoreCase = true)
    if (hit < 0) {
        keys.firstOrNull { it.contains(query, true) }?.let { return it }
        secondaryKeys.firstOrNull { it.contains(query, true) }?.let { return it }
    }
    val start = (hit - 4).coerceAtLeast(0)
    val snippet = markdownExcerpt(text.substring(start, minOf(text.length, start + 180))).trim().replace('\n', ' ')
    return if (start > 0) "…$snippet" else snippet
}

@Composable
private fun EntryPreview(entry: WorldEntry, query: String, pending: Boolean, expand: () -> Unit) {
    val locked = entry.unsupported
    val warning = WarningInk
    val snippet = remember(entry, query) { if (locked != null) "已停用 · $locked" else entry.preview(query) }
    val hit = if (query.isBlank()) -1 else snippet.indexOf(query, ignoreCase = true)
    val highlight = SearchHighlight
    val onHighlight = OnSearchHighlight
    Row(Modifier.fillMaxWidth().clickable(onClick = expand).heightIn(min = Spacing.Xxxl.size).padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (locked != null) {
            Glyph(AppIcons.Lock, size = IconSizes.Small, tint = warning)
            Spacer(Modifier.width(Spacing.Xs.size))
        } else {
            Text(if (entry.constant) "常驻" else "关键词", style = NoteTextStyle)
            Spacer(Modifier.width(10.dp))
        }
        Text(buildAnnotatedString {
            append(snippet)
            if (hit >= 0) addStyle(SpanStyle(color = onHighlight, background = highlight, fontWeight = Title), hit, hit + query.length)
        }, Modifier.weight(1f), style = SectionTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when {
                locked != null -> warning
                !entry.enabled -> Muted
                else -> Ink
            })
        if (pending) Text("有草稿", Modifier.padding(start = 6.dp), style = NoteTextStyle, color = Muted)
    }
}

@Composable
private fun EntryRow(
    entry: WorldEntry, query: String, pending: Boolean, expanded: Boolean, canToggle: Boolean,
    expand: () -> Unit, edit: () -> Unit, read: () -> Unit, toggle: (Boolean) -> Unit
) {
    val transition = updateTransition(expanded)
    val resize = motionTween<IntSize>(TransitionMillis)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.title.ifBlank { "未命名条目" },
                Modifier.weight(1f).clickable(onClick = expand).animateContentSize(resize)
                    .heightIn(min = TouchTarget).wrapContentHeight(),
                style = SubheadingStyle,
                color = if (entry.enabled && entry.unsupported == null) Ink else Muted,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            if (pending && expanded) Text("有草稿", style = NoteTextStyle, color = Muted)
            IconButton(edit) { Glyph(AppIcons.Edit, "编辑${entry.title}", IconSizes.Compact, Muted) }
            SwitchControl("启用${entry.title}", entry.enabled, enabled = canToggle && entry.unsupported == null,
                compact = true, change = toggle)
        }
        val scale = LocalMotionScale.current
        transition.AnimatedContent(transitionSpec = {
            val exitTime = (TransitionMillis - FeedbackMillis) * scale
            val enter = fadeIn(tween(FeedbackMillis * scale, delayMillis = exitTime))
            (enter togetherWith fadeOut(tween(exitTime))).using(SizeTransform { _, _ -> resize })
        }) { open ->
            if (open) Column(Modifier.padding(bottom = RowPadding)) {
                EntryContent(entry, read)
            } else EntryPreview(entry, query, pending, expand)
        }
    }
}

@Composable
private fun EntryContent(entry: WorldEntry, read: (() -> Unit)? = null) {
    MarkdownBody(entry.text, Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 6.dp),
        LocalTextStyle.current.merge(ReadingTextStyle))
    Row {
        Column(Modifier.weight(1f)) {
            val rules = entry.rules
            when {
                entry.unsupported != null -> EntryRule("触发", "已停用 · ${entry.unsupported}")
                entry.constant -> EntryRule("触发", "常驻")
                else -> {
                    EntryRule("触发", "关键词 · " + entry.keys.joinToString("、").ifBlank { "未填写" })
                    if (entry.secondaryKeys.isNotEmpty()) {
                        EntryRule("附加", "${entry.condition.label} · ${entry.secondaryKeys.joinToString("、")}")
                    }
                    EntryRule("匹配", buildList {
                        add(when (rules.regex) { null -> "自动识别"; true -> "正则表达式"; false -> "普通文本" })
                        if (rules.regex != true && rules.whole) add("整词")
                        if (entry.caseSensitive) add("区分大小写")
                        add(entry.scanDepth?.let { "最近 $it 条" } ?: "跟随全局")
                    }.joinToString(" · "))
                }
            }
            EntryRule("插入", when {
                entry.position != BookPosition.Default -> entry.placement
                entry.insertionOrder == null -> "默认"
                else -> "默认 · ${entry.placement}"
            })
            EntryRule("时效", rules.timing)
            EntryRule("递归", rules.recursion)
            EntryRule("互斥", rules.groupSummary)
        }
        if (read != null) IconButton(read, Modifier.offset(y = (-9).dp)) {
            Glyph(AppIcons.Expand, "全屏阅读", IconSizes.Compact, Muted)
        }
    }
}

@Composable
private fun EntryRule(label: String, value: String) {
    if (value.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = EntryRuleStyle, color = Muted)
        Text(value, style = EntryRuleStyle, color = Muted)
    }
}
