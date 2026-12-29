package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.data.local.exchange.importBook
import io.github.kineks0_0.luminaweave.data.local.library.ShelfPreview
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.Heading
import io.github.kineks0_0.luminaweave.ui.components.ItemMenu
import io.github.kineks0_0.luminaweave.ui.components.TabPager
import io.github.kineks0_0.luminaweave.ui.components.UnderlineTabs
import io.github.kineks0_0.luminaweave.ui.components.rememberTabPagerState
import io.github.kineks0_0.luminaweave.ui.library.character.CharacterShelf
import io.github.kineks0_0.luminaweave.ui.library.persona.PersonaEditor
import io.github.kineks0_0.luminaweave.ui.library.persona.PersonaShelf
import io.github.kineks0_0.luminaweave.ui.library.plugin.PluginShelf
import io.github.kineks0_0.luminaweave.ui.library.script.ScriptLibrary
import io.github.kineks0_0.luminaweave.ui.library.worldbook.BookEditor
import io.github.kineks0_0.luminaweave.ui.library.worldbook.BookShelf
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

private enum class LibrarySection(val label: String) {
    Character("角色"), Book("世界书"), Scripts("正则"), Persona("我的身份"), Plugins("我的插件")
}

@Composable
private fun shelf(state: AppState, section: LibrarySection): Pair<Map<String, String?>?, @Composable (LibraryItem) -> Unit> {
    val kind = when (section) {
        LibrarySection.Character -> Kind.Character
        LibrarySection.Persona -> Kind.Persona
        LibrarySection.Book -> Kind.Book
        else -> return null to {}
    }
    val query = when (kind) {
        Kind.Character -> state.roleSearch.trim()
        Kind.Book -> state.bookSearch.trim()
        else -> ""
    }
    val preferred = if (kind == Kind.Persona) state.library.defaultPersona else null
    return key(kind, query, preferred) {
        var limit by remember { mutableIntStateOf(30) }
        var rows by remember { mutableStateOf<List<ShelfPreview>>(emptyList()) }
        LaunchedEffect(limit) {
            state.shelfPage(kind, query, preferred, limit + 1)?.collect { rows = it }
        }
        val previews = remember(rows, limit) {
            if (state.persistent) rows.take(limit).associate { it.id to it.preview } else null
        }
        val menu: @Composable (LibraryItem) -> Unit = { item ->
            if (rows.size > limit && rows[limit - 1].id == item.id) {
                LaunchedEffect(limit) { limit += 30 }
            }
            ItemMenu(state, item)
        }
        previews to menu
    }
}

@Composable
internal fun Library(state: AppState) {
    val sections = LibrarySection.entries
    val pager = rememberTabPagerState(sections.size)
    val focus = LocalFocusManager.current
    LaunchedEffect(pager.currentPage) { focus.clearFocus() }
    var persona by remember { mutableStateOf<Persona?>(null) }
    var creatingBook by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var imported by remember { mutableStateOf<WorldBook?>(null) }
    var invalidBook by remember { mutableStateOf(false) }
    val pickBook = rememberFilePicker(FileKind.Json) { bytes ->
        scope.launch {
            val book = withContext(Dispatchers.Default) {
                runCatching { importBook(requireNotNull(bytes).decodeToString()) }.getOrNull()
            }
            invalidBook = book == null
            if (book != null) imported = book.copy(title = state.library.suggestName(Kind.Book, book.title))
        }
    }
    val importCard = rememberFilePicker(FileKind.Character, state::importCharacter)
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = PageInset)) {
            Heading(state, Tab.Library) {
                when (sections[pager.currentPage]) {
                    LibrarySection.Character -> {
                        IconButton(importCard) { Glyph(AppIcons.Upload, "导入角色卡") }
                        IconButton({ state.characterDraft = CharacterDraft() }) { Glyph(AppIcons.Plus, "新建角色") }
                    }
                    LibrarySection.Persona -> IconButton({ persona = Persona() }) { Glyph(AppIcons.Plus, "新建身份") }
                    LibrarySection.Book -> {
                        IconButton(pickBook) { Glyph(AppIcons.Upload, "导入世界书") }
                        IconButton({ creatingBook = true }) { Glyph(AppIcons.Plus, "新建世界书") }
                    }
                    LibrarySection.Scripts, LibrarySection.Plugins -> Unit
                }
            }
        }
        UnderlineTabs(sections.map { it.label }, pager, edgePadding = PageInset)
        // 标题和标签先参与淡入，下一帧再组合搜索栏和分页内容。
        val showPages by produceState(false) { withFrameNanos { value = true } }
        if (!showPages) return@Column
        TabPager(pager, Modifier.fillMaxSize(), retainedPage = LibrarySection.Character.ordinal) { index ->
            val section = sections[index]
            val (page, menu) = shelf(state, section)
            val inset = if (section == LibrarySection.Character) 0.dp else PageInset
            Column(Modifier.fillMaxSize().padding(horizontal = inset)) {
                when (section) {
                    LibrarySection.Character -> CharacterShelf(
                        page?.let { rows ->
                            state.library.roles.asSequence().filter { it.id in rows }.take(rows.size).toList()
                        } ?: state.matchingRoles,
                        page.orEmpty(), state.roleSearch, state.roleGrid,
                        { state.roleSearch = it }, state::changeRoleGrid, state::show, menu)
                    LibrarySection.Persona -> PersonaShelf(state.defaultProfile,
                        state.otherProfiles.filter { page == null || it.id in page }, page.orEmpty(), { persona = it }, menu)
                    LibrarySection.Book -> BookShelf(
                        state.matchingBooks.filter { page == null || it.item.id in page }, state.bookSearch,
                        { state.bookSearch = it }, { state.bookId = it }, menu)
                    LibrarySection.Scripts -> ScriptLibrary(state)
                    LibrarySection.Plugins -> PluginShelf(state)
                }
            }
        }
    }
    persona?.let { PersonaEditor(state, it) { persona = null } }
    if (creatingBook || imported != null) BookEditor(state, imported) { creatingBook = false; imported = null }
    if (invalidBook) AlertDialog(onDismissRequest = { invalidBook = false }, title = { Text("无法识别世界书 JSON") },
        confirmButton = { TextButton({ invalidBook = false }) { Text("知道了") } })
}
