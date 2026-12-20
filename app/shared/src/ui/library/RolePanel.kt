package io.github.kineks0_0.luminaweave.ui.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import io.github.kineks0_0.luminaweave.ui.sessions.ImportChatButton
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.markdownExcerpt
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.Action
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun RolePanel(state: AppState, closeDrawer: () -> Unit) {
    val role = state.roleDetail
    var loaded by remember(role) { mutableStateOf(false) }
    LaunchedEffect(role) {
        withContext(Dispatchers.Default) {
            role.bio
            role.openings.size
            role.scripts.size
        }
        loaded = true
    }
    val roles = if (state.tab == Tab.Library) state.matchingRoles else emptyList()
    val index = roles.indexOf(role)
    var selected by remember(role.id, role.openings, role.defaultOpening) { mutableIntStateOf(role.defaultOpening) }
    var expanded by remember(role.id) { mutableStateOf(false) }
    val persona = state.library.name(state.library.defaultPersona)
    DetailPage("角色详情", { state.panel = null }, {
        Row {
            ImportChatButton(state, role, closeDrawer)
            IconButton({ state.editCharacter(role) }) { Glyph(AppIcons.Edit, "编辑角色") }
        }
    }) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Portrait(role, Modifier.fillMaxWidth().aspectRatio(1.9f).clip(RoundedCornerShape(RoleCoverRadius)))
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (index >= 0) IconButton({ state.show(roles[index - 1]) }, enabled = index > 0) {
                    Glyph(AppIcons.ChevronLeft, "上一个角色", tint = LocalContentColor.current)
                }
                Text(role.title, Modifier.weight(1f), textAlign = TextAlign.Center, style = LocalTextStyle.current.merge(RoleNameStyle))
                if (index >= 0) IconButton({ state.show(roles[index + 1]) }, enabled = index < roles.lastIndex) {
                    Glyph(AppIcons.ChevronRight, "下一个角色", tint = LocalContentColor.current)
                }
            }
            if (!loaded) return@Column
            if (role.bio.isNotBlank()) Text(remember(role.bio) { markdownExcerpt(role.bio) }, Modifier.fillMaxWidth(), color = Muted, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = ExcerptTextStyle.lineHeight)
            TextButton({ state.togglePin(role) }, Modifier.align(Alignment.CenterHorizontally)) {
                Glyph(AppIcons.Pin, size = 16)
                Text(if (role in state.library.pinned) "取消置顶" else "置顶", Modifier.padding(start = 6.dp))
            }
            if (role.openings.size > 1 || role.opening.isNotBlank()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("开场白", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
                    if (role.openings.size > 1) OpeningPicker(role.openings, selected, { selected = it })
                }
                MarkdownBody(remember(role, selected, persona) { role.greeting(selected, persona).ifBlank { "无开场白" } },
                    Modifier.padding(top = 8.dp, bottom = 16.dp), style = LocalTextStyle.current.merge(ReadingTextStyle))
            }
            HorizontalDivider()
            SettingHeader(expanded) { expanded = !expanded }
            Expandable(expanded) {
                val body = Modifier.padding(top = 6.dp, bottom = 16.dp)
                if (role.bio.isNotBlank()) {
                    Text("描述", fontWeight = Title)
                    MarkdownBody(role.bio, body, LocalTextStyle.current.merge(SummaryTextStyle))
                }
                for ((label, value) in listOf("性格" to role.personality,
                        "场景" to role.scenario, "示例对话" to role.examples)) {
                    if (value.isNotBlank()) {
                        Text(label, fontWeight = Title)
                        Text(value, body, lineHeight = SummaryTextStyle.lineHeight)
                    }
                }
            }
            PanelRow(AppIcons.Document, "角色正则", "${role.scripts.size} 条") {
                state.scriptOwner = ScriptOwner(ScriptSource.Character, role.id)
            }
            val books = state.library.books.filter { it.first.id == role.id }
            if (books.isNotEmpty()) {
                Text("关联世界书", Modifier.padding(top = RowPadding), style = SubheadingStyle)
                for ((_, id) in books) {
                    PanelRow(AppIcons.Book, state.library.name(id).orEmpty()) { state.bookId = id }
                }
            }
        }
        if (loaded) Box(Modifier.padding(vertical = RowPadding)) {
            Action("新建会话") {
                state.start(role, selected)
                closeDrawer()
            }
        }
    }
}

@Composable
internal fun SettingHeader(expanded: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("角色设定", Modifier.weight(1f), style = LocalTextStyle.current.merge(SubheadingStyle))
        DisclosureArrow(expanded, size = 20)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpeningPicker(
    values: List<String>, selected: Int, select: (Int) -> Unit,
    add: (() -> Unit)? = null, remove: ((Int) -> Unit)? = null
) {
    var visible by remember { mutableStateOf(false) }
    TextButton({ visible = true }) {
        Text("${selected + 1} / ${values.size}")
        Glyph(AppIcons.ChevronDown, "选择开场白", 18)
    }
    if (visible) ModalBottomSheet(onDismissRequest = { visible = false }, containerColor = PanelSurface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text(if (add == null) "选择开场白" else "选择默认开场白",
                Modifier.align(Alignment.CenterHorizontally), style = LocalTextStyle.current.merge(SheetTitleStyle))
            values.forEachIndexed { index, value ->
                Row(Modifier.fillMaxWidth().clickable { select(index); visible = false }.padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("开场白 ${index + 1}", color = Muted, fontSize = NoteTextStyle.fontSize)
                        Text(value.ifBlank { "无开场白" }, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = ExcerptTextStyle.lineHeight)
                    }
                    if (index == selected) Glyph(AppIcons.Check, "已选中", 20)
                    if (remove != null && (values.size > 1 || value.isNotBlank())) {
                        IconButton({ remove(index); visible = false }) {
                            Glyph(AppIcons.Delete, "删除开场白 ${index + 1}", 18)
                        }
                    }
                }
            }
            if (add != null) TextButton({ add(); visible = false }) {
                Glyph(AppIcons.Plus, size = 18)
                Text("新增开场白", Modifier.padding(start = 8.dp))
            }
        }
    }
}
