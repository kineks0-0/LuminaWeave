package io.github.kineks0_0.luminaweave.ui.library

import io.github.kineks0_0.luminaweave.ui.render.MarkdownBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import io.github.kineks0_0.luminaweave.ui.sessions.ImportChatButton
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

private class RoleSection(val label: String, val text: String, val change: (CharacterDraft, String) -> CharacterDraft)

@Composable
internal fun RolePanel(
    state: AppState, closeDrawer: () -> Unit, role: Role = state.roleDetail,
    back: () -> Unit = { state.panel = null }, switch: (Role) -> Unit = state::show
) = key(role.id) {
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) {
            role.bio
            val _ = role.openings.firstOrNull()
            role.scripts.size
        }
        loaded = true
    }
    val roles = if (state.tab == Tab.Library && role in state.matchingRoles) state.matchingRoles else state.library.roles
    val index = roles.indexOf(role)
    var selection by remember { mutableIntStateOf(role.defaultOpening) }
    val selected = if (loaded && selection !in role.openings.indices) role.defaultOpening else selection
    val persona = state.library.name(state.library.defaultPersona)
    var editing by remember { mutableStateOf<RoleSection?>(null) }
    var bookId by remember { mutableStateOf<String?>(null) }
    val pager = rememberTabPagerState(4)
    val scroll = List(3) { rememberScrollState() }
    val scripts = rememberLazyListState()
    val header = remember { DetailHeader() }
    val multiple = loaded && role.openings.size > 1
    fun editOpening() {
        val label = if (multiple) "开场白 ${selected + 1}" else "开场白"
        editing = RoleSection(label, role.openings[selected]) { draft, text -> draft.withOpening(text, selected) }
    }
    DetailPage(if (header.collapsed) role.title else "角色详情", back, {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ImportChatButton(state, role, closeDrawer)
            IconButton({ state.editCharacter(role) }, enabled = loaded) {
                Glyph(AppIcons.Edit, "编辑角色", tint = LocalContentColor.current)
            }
        }
    }, contentInset = 0.dp, titleInset = TouchTarget * 2) {
        Column(Modifier.weight(1f).nestedScroll(header)) {
            header.Cover {
                Box {
                    Portrait(role, Modifier.fillMaxWidth().aspectRatio(1.9f).clip(RoundedCornerShape(RoleCoverRadius)))
                    val pinned = role in state.library.pinned
                    IconToggleButton(pinned, { state.togglePin(role) }, Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                        Box(Modifier.background(if (pinned) Ink else PageSurface.copy(alpha = .86f), CircleShape).padding(9.dp)) {
                            Glyph(AppIcons.Pin, if (pinned) "取消置顶" else "置顶", IconSizes.Compact, if (pinned) PageSurface else Ink)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = Spacing.Sm.size), verticalAlignment = Alignment.CenterVertically) {
                    if (index >= 0) IconButton({ switch(roles[index - 1]) }, enabled = index > 0) {
                        Glyph(AppIcons.ChevronLeft, "上一个角色", tint = LocalContentColor.current)
                    }
                    Text(role.title, Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.merge(RoleNameStyle))
                    if (index >= 0) IconButton({ switch(roles[index + 1]) }, enabled = index < roles.lastIndex) {
                        Glyph(AppIcons.ChevronRight, "下一个角色", tint = LocalContentColor.current)
                    }
                }
            }
            if (state.library.drafts(role.id).name != null) {
                Text("名称有草稿", Modifier.align(Alignment.CenterHorizontally), color = Muted, style = NoteTextStyle)
            }
            UnderlineTabs(listOf("开场白", "设定", "世界书", "正则"), pager, edgePadding = PageInset, fixed = true)
            if (loaded) TabPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                val pageContent = Modifier.fillMaxSize().padding(horizontal = PageInset)
                if (page == 3) {
                    Column(pageContent) {
                        ScriptShelf(role.title, role.scripts, scripts) {
                            state.updateScripts(it, ScriptOwner(ScriptSource.Character, role.id))
                        }
                    }
                    return@TabPager
                }
                Column(pageContent.verticalScroll(scroll[page]).padding(top = Spacing.Sm.size, bottom = Spacing.Lg.size)) {
                    when (page) {
                        0 -> {
                            if (multiple) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    OpeningPicker(role.openings, selected, { selection = it }, default = role.defaultOpening)
                                    Text("默认第 ${role.defaultOpening + 1} 条", Modifier.weight(1f),
                                        color = Muted, style = NoteTextStyle)
                                    IconButton(::editOpening) { Glyph(AppIcons.Edit, "编辑开场白 ${selected + 1}", IconSizes.Compact) }
                                }
                            }
                            val greeting = remember(role, selected, persona) { role.greeting(selected, persona).ifBlank { "无开场白" } }
                            MarkdownBody(greeting, Modifier.fillMaxWidth(), LocalTextStyle.current.merge(ReadingTextStyle),
                                firstLineAction = if (multiple) null else ({
                                    IconButton(::editOpening) { Glyph(AppIcons.Edit, "编辑开场白", IconSizes.Compact) }
                                }))
                        }
                        1 -> {
                            val sections = listOf(
                                RoleSection("描述", role.bio) { d, v -> d.copy(role = d.role.copy(bio = v)) },
                                RoleSection("性格", role.personality) { d, v -> d.copy(role = d.role.copy(personality = v)) },
                                RoleSection("场景", role.scenario) { d, v -> d.copy(role = d.role.copy(scenario = v)) },
                                RoleSection("示例对话", role.examples) { d, v -> d.copy(role = d.role.copy(examples = v)) }
                            )
                            for (section in sections) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(section.label, Modifier.weight(1f), style = SubheadingStyle)
                                    IconButton({ editing = section }) { Glyph(AppIcons.Edit, "编辑${section.label}", IconSizes.Compact) }
                                }
                                if (section.text.isNotBlank()) MarkdownBody(section.text, Modifier.padding(bottom = RowPadding),
                                    LocalTextStyle.current.merge(SummaryTextStyle))
                            }
                        }
                        2 -> {
                            val books = state.library.books.filter { it.first.id == role.id }
                            if (books.isEmpty()) Text("暂无关联世界书", color = Muted)
                            for ((_, id) in books) PanelRow(AppIcons.Book, state.library.name(id).orEmpty()) { bookId = id }
                        }
                    }
                }
            }
        }
        if (loaded) Box(Modifier.padding(horizontal = PageInset, vertical = RowPadding)) {
            Action("新建会话") {
                state.start(role, selected)
                closeDrawer()
            }
        }
    }
    DetailOverlay(editing) { section ->
        var text by remember { mutableStateOf(section.text) }
        val saver = rememberAutoSave({ text }) { value ->
            val latest = state.characterFor(state.library.role(role.id))
            state.saveCharacter(section.change(latest, value), false, keepEditing = true,
                draftName = state.library.drafts(role.id).name)
        }
        AutoTextEditor(section.label, text, { text = it }, { saver.flush { editing = null } }) { saver.Status() }
    }
    DetailOverlay(bookId) { BookPage(state, it, closeDrawer) { bookId = null } }
}

@Composable
internal fun SettingHeader(expanded: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("角色设定", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
        DisclosureArrow(expanded, size = IconSizes.Medium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpeningPicker(
    values: List<String>, selected: Int, select: (Int) -> Unit,
    add: (() -> Unit)? = null, remove: ((Int) -> Unit)? = null, default: Int = selected
) {
    var visible by remember { mutableStateOf(false) }
    TextButton({ visible = true }) {
        Text("${selected + 1} / ${values.size}")
        Glyph(AppIcons.ChevronDown, "选择开场白", IconSizes.Compact)
    }
    if (visible) PanelSheet(onDismissRequest = { visible = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.Xl.size, vertical = 10.dp)) {
            Text(if (add == null) "选择开场白" else "选择默认开场白",
                Modifier.align(Alignment.CenterHorizontally), style = LocalTextStyle.current.merge(SheetTitleStyle))
            values.forEachIndexed { index, value ->
                Row(Modifier.fillMaxWidth().clickable { select(index); visible = false }.padding(vertical = Spacing.Lg.size),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("开场白 ${index + 1}" + if (index == default) " · 默认" else "", color = Muted, fontSize = NoteTextStyle.fontSize)
                        Text(value.ifBlank { "无开场白" }, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = ExcerptTextStyle.lineHeight)
                    }
                    if (index == selected) Glyph(AppIcons.Check, "已选中", IconSizes.Medium)
                    if (remove != null && (values.size > 1 || value.isNotBlank())) {
                        IconButton({ remove(index); visible = false }) {
                            Glyph(AppIcons.Delete, "删除开场白 ${index + 1}", IconSizes.Compact)
                        }
                    }
                }
            }
            if (add != null) TextButton({ add(); visible = false }) {
                Glyph(AppIcons.Plus, size = IconSizes.Compact)
                Text("新增开场白", Modifier.padding(start = Spacing.Sm.size))
            }
        }
    }
}
