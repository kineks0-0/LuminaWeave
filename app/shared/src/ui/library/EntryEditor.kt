package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.prompt.PromptInput
import io.github.kineks0_0.luminaweave.domain.prompt.ChatComponents
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryDraft
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryIssue
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryRules
import io.github.kineks0_0.luminaweave.domain.worldbook.withPending
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

internal val EntryRules.timing get() = buildList {
    if (probability != 100.0) add("概率 ${probability.toString().removeSuffix(".0")}%")
    if (delay > 0) add("延迟 $delay 轮")
    if (sticky > 0) add("持续 $sticky 轮")
    if (cooldown > 0) add("冷却 $cooldown 轮")
}.joinToString(" · ")

internal val EntryRules.recursion get() = buildList {
    if (recursionOnly) add("仅递归")
    if (excludeRecursion) add("排除递归")
    if (preventRecursion) add("阻止触发其他条目")
}.joinToString(" · ")

internal val EntryRules.groupSummary get() = if (group.isBlank()) "" else
    "$group · 权重 $weight" + if (priority) " · 组内优先" else ""

@Composable
private fun RuleSection(
    title: String, summary: String, expanded: Boolean, toggle: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = RowPadding),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = Title)
            if (!expanded && summary.isNotBlank()) Text(summary, style = NoteTextStyle, color = Muted)
        }
        DisclosureArrow(expanded)
    }
    Expandable(expanded, content = content)
}

@Composable
internal fun EntryEditor(
    state: AppState, book: WorldBook, initialIndex: Int, close: () -> Unit,
    moved: (Int, Int) -> Unit, removed: (Int) -> Unit
) {
    var index by remember { mutableIntStateOf(initialIndex) }
    val existing = book.entries.getOrNull(index)
    val pending = state.library.drafts(book.id).entries[index]
    val initial = remember { pending ?: EntryDraft(existing ?: WorldEntry()) }
    var entry by remember { mutableStateOf(initial.entry) }
    var keyword by remember { mutableStateOf(initial.keyword) }
    var secondary by remember { mutableStateOf(initial.secondary) }
    var depth by remember { mutableStateOf(initial.depth) }
    var order by remember { mutableStateOf(initial.order) }
    var invalid by remember { mutableStateOf(initial.invalidNumbers) }
    var sample by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    var recursion by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pager = rememberTabPagerState(3)
    val scroll = List(3) { rememberScrollState() }
    val current by remember { derivedStateOf { EntryDraft(entry, keyword, secondary, depth, order, invalid) } }
    val saver = rememberAutoSave({ current }) { draft ->
        val size = state.library.book(book.id).entries.size
        val saved = state.saveEntry(book.id, index, draft)
        if (saved && index > size && draft.issue == null) {
            moved(index, size)
            index = size
        }
        saved
    }
    val draft = current.value
    val issue = current.issue
    val focus = remember { EntryIssue.entries.associateWith { FocusRequester() } }
    @Composable
    fun NumberField(label: String, field: EntryIssue, number: Int, unit: String, change: (Int) -> Unit) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = RowTextStyle)
            AppTextField(invalid[field] ?: number.toString(), { input ->
                if (input.all(Char::isDigit)) {
                    val parsed = input.toIntOrNull()
                    if (parsed == null || field == EntryIssue.Probability && parsed > 100) {
                        invalid = invalid + (field to input)
                    } else {
                        invalid = invalid - field
                        change(parsed)
                    }
                }
            }, Modifier.width(110.dp).focusRequester(focus.getValue(field)), singleLine = true,
                suffix = { Text(unit) }, isError = field in invalid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
    }
    DetailPage(book.title, { saver.flush(close) }, { saver.Status(pending != null) },
        contentInset = 0.dp, titleInset = TouchTarget * 2) {
        UnderlineTabs(listOf("正文", "触发", "插入"), pager, edgePadding = PageInset, fixed = true)
        if (issue != null && (pending != null || current != initial)) {
            TextButton({
                when (issue) {
                    EntryIssue.Secondary, EntryIssue.Scan -> matching = true
                    EntryIssue.Probability, EntryIssue.Delay, EntryIssue.Sticky, EntryIssue.Cooldown -> timing = true
                    EntryIssue.Weight -> recursion = true
                    else -> Unit
                }
                scope.launch {
                    pager.pager.scrollToPage(issue.page)
                    withFrameNanos { }
                    focus.getValue(issue).requestFocus()
                }
            }, Modifier.padding(horizontal = PageInset)) { Text(issue.label, color = MaterialTheme.colorScheme.error) }
        }
        TabPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
            val pageContent = Modifier.fillMaxSize().padding(horizontal = PageInset)
            when (page) {
                0 -> Column(pageContent) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val name = rememberInputState(entry.title) { entry = entry.copy(title = it) }
                        BasicTextField(name.state,
                            Modifier.weight(1f).focusRequester(focus.getValue(EntryIssue.Title)).padding(top = 10.dp).inputBackground(RoundedCornerShape(PanelRadius))
                                .padding(horizontal = Spacing.Lg.size, vertical = RowPadding).semantics { contentDescription = "条目名称" },
                            inputTransformation = name, lineLimits = TextFieldLineLimits.SingleLine,
                            cursorBrush = SolidColor(Ink), textStyle = EntryTitleStyle.copy(color = Ink),
                            decorator = { field ->
                                Box {
                                    if (entry.title.isEmpty()) Text("条目名称", color = Muted, fontSize = EntryTitleStyle.fontSize)
                                    field()
                                }
                            })
                        if (existing != null || pending != null) IconButton({ deleting = true }) { Glyph(AppIcons.Delete, "删除条目", IconSizes.Medium) }
                    }
                    val body = rememberInputState(entry.text) { entry = entry.copy(text = it) }
                    BasicTextField(body.state,
                        Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp).inputBackground().padding(Spacing.Lg.size)
                            .focusRequester(focus.getValue(EntryIssue.Body))
                            .semantics { contentDescription = "条目正文" },
                        inputTransformation = body, cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle, decorator = { field ->
                            Box(Modifier.fillMaxSize()) {
                                if (entry.text.isEmpty()) Text("条目正文", color = Muted, fontSize = EditorTextStyle.fontSize)
                                field()
                            }
                        })
                }
                1 -> Column(pageContent.verticalScroll(scroll[1]).padding(vertical = RowPadding)) {
                    entry.unsupported?.let { Text("已停用 · $it", color = Muted) }
                        ?: entry.originalRule?.takeIf { it != draft.trigger }?.let { Text("导入时 · $it", color = Muted) }
                    if (entry.unsupported != null) {
                        Row(Modifier.heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                            Text("启用条目", Modifier.weight(1f), style = RowTextStyle)
                            LockedSwitch(entry.enabled)
                        }
                    } else SwitchRow("启用条目", entry.enabled) { entry = entry.copy(enabled = it) }
                    val ai = entry.rules.aiCondition
                    FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("触发方式", Modifier.weight(1f))
                        FilterChip(entry.constant && entry.unsupported == null, {
                            entry = entry.copy(constant = true, unsupported = null, rules = entry.rules.copy(aiCondition = null))
                        }, { Text("常驻") }, enabled = entry.canChangeTrigger)
                        FilterChip(!entry.constant && ai == null && entry.unsupported == null, {
                            entry = entry.copy(constant = false, unsupported = null, rules = entry.rules.copy(aiCondition = null))
                        }, { Text("关键词") }, enabled = entry.canChangeTrigger)
                        FilterChip(!entry.constant && ai != null && entry.unsupported == null, {
                            entry = entry.copy(constant = false, unsupported = null, rules = entry.rules.copy(aiCondition = ai.orEmpty()))
                        }, { Text("AI 条件") }, enabled = entry.canChangeTrigger)
                    }
                    if (!entry.constant && entry.unsupported == null) {
                        SwitchRow("允许聊天辅助查询", entry.rules.allowAgent) {
                            entry = entry.copy(rules = entry.rules.copy(allowAgent = it))
                        }
                        if (ai != null) AppTextField(ai, {
                            entry = entry.copy(rules = entry.rules.copy(aiCondition = it))
                        }, Modifier.fillMaxWidth().focusRequester(focus.getValue(EntryIssue.AI)),
                            label = { Text("触发条件") }, placeholder = { Text("主角已进入王城，仅提及时不触发") }, minLines = 2)
                        KeyField(if (ai == null) "主关键词" else "前置关键词（可选）", entry.keys, keyword, { keyword = it },
                            Modifier.focusRequester(focus.getValue(EntryIssue.Keys)).focusRequester(focus.getValue(EntryIssue.Pattern))) {
                            entry = entry.copy(keys = it)
                        }
                        val modes = mapOf(null to "自动识别 /正则/", false to "普通文本", true to "正则表达式")
                        val summary = buildList {
                            if (draft.secondaryKeys.isNotEmpty()) add("${entry.condition.label}「${draft.secondaryKeys.joinToString("、")}」")
                            add(modes.getValue(entry.rules.regex))
                            if (entry.rules.whole && entry.rules.regex != true) add("整词")
                            if (entry.caseSensitive) add("区分大小写")
                            add("扫描 ${draft.scanDepth ?: state.library.scanDepth} 条")
                        }.joinToString(" · ")
                        RuleSection("附加条件与匹配", summary, matching, { matching = !matching }) {
                            KeyField("附加关键词", entry.secondaryKeys, secondary, { secondary = it },
                                Modifier.focusRequester(focus.getValue(EntryIssue.Secondary))) {
                                entry = entry.copy(secondaryKeys = it)
                            }
                            if (draft.secondaryKeys.isNotEmpty()) {
                                MenuSetting("附加条件", entry.condition.label) {
                                    for (condition in KeyCondition.entries) {
                                        Option(condition.label, condition == entry.condition) { entry = entry.copy(condition = condition) }
                                    }
                                }
                            }
                            MenuSetting("匹配方式", modes.getValue(entry.rules.regex)) {
                                for ((value, label) in modes) Option(label, value == entry.rules.regex) {
                                    entry = entry.copy(rules = entry.rules.copy(regex = value))
                                }
                            }
                            draft.invalidKey?.let { Text("无效的正则：$it", color = MaterialTheme.colorScheme.error) }
                            if (entry.rules.regex != true) CheckRow("整词匹配", entry.rules.whole) {
                                entry = entry.copy(rules = entry.rules.copy(whole = it))
                            }
                            CheckRow("区分大小写", entry.caseSensitive) { entry = entry.copy(caseSensitive = it) }
                            AppTextField(depth, { if (it.all(Char::isDigit)) depth = it },
                                Modifier.fillMaxWidth().focusRequester(focus.getValue(EntryIssue.Scan)),
                                label = { Text(if (depth.isEmpty()) "扫描深度 · 跟随全局 ${state.library.scanDepth} 条" else "扫描深度（条）") },
                                trailingIcon = { if (depth.isNotEmpty()) TextButton({ depth = "" }) { Text("清空") } },
                                singleLine = true, isError = issue == EntryIssue.Scan, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            AppTextField(sample, { sample = it }, Modifier.fillMaxWidth().padding(top = Spacing.Sm.size), label = { Text("测试文本") })
                            if (sample.isNotBlank() && draft.invalidKey == null) {
                                val test = draft.copy(enabled = true, text = "测试", rules = draft.rules.copy(
                                    delay = 0, probability = 100.0, recursionOnly = false))
                                val chat = state.currentOrNull?.draftPlan?.input
                                val result = ChatComponents.worldBooks.evaluate(PromptInput(turn = sample, story = chat?.story,
                                    role = chat?.role?.takeIf { chat.settings.character }, persona = chat?.user, scripts = emptyList(),
                                    books = listOf(book.copy(entries = listOf(test))), scanDepth = state.library.scanDepth), debug = true)
                                Text(result.traces.single().reason, style = NoteTextStyle)
                                Text("仅测试匹配，忽略概率、延迟和仅递归限制。", style = NoteTextStyle, color = Muted)
                            }
                        }
                    }
                    if (entry.unsupported == null) {
                        val rules = entry.rules
                        RuleSection("概率与时效", rules.timing, timing, { timing = !timing }) {
                            NumberField("触发概率", EntryIssue.Probability, rules.probability.toInt(), "%") {
                                entry = entry.copy(rules = rules.copy(probability = it.toDouble()))
                            }
                            NumberField("延迟触发", EntryIssue.Delay, rules.delay, "轮") { entry = entry.copy(rules = rules.copy(delay = it)) }
                            NumberField("持续生效", EntryIssue.Sticky, rules.sticky, "轮") { entry = entry.copy(rules = rules.copy(sticky = it)) }
                            NumberField("冷却", EntryIssue.Cooldown, rules.cooldown, "轮") { entry = entry.copy(rules = rules.copy(cooldown = it)) }
                        }
                        val summary = listOfNotNull(rules.recursion.ifEmpty { null },
                            rules.groupSummary.takeIf { it.isNotEmpty() }?.let { "互斥组 $it" }).joinToString(" · ")
                        RuleSection("递归与互斥组", summary, recursion, { recursion = !recursion }) {
                            CheckRow("仅递归触发", rules.recursionOnly) {
                                entry = entry.copy(rules = rules.copy(recursionOnly = it, excludeRecursion = false))
                            }
                            CheckRow("排除递归触发", rules.excludeRecursion) {
                                entry = entry.copy(rules = rules.copy(excludeRecursion = it, recursionOnly = false))
                            }
                            CheckRow("阻止触发其他条目", rules.preventRecursion) {
                                entry = entry.copy(rules = rules.copy(preventRecursion = it))
                            }
                            AppTextField(rules.group, { entry = entry.copy(rules = rules.copy(group = it)) },
                                Modifier.fillMaxWidth(), label = { Text("互斥组") }, singleLine = true)
                            if (rules.group.isNotBlank()) {
                                NumberField("组内权重", EntryIssue.Weight, rules.weight, "") { entry = entry.copy(rules = rules.copy(weight = it)) }
                                CheckRow("组内优先", rules.priority) { entry = entry.copy(rules = rules.copy(priority = it)) }
                            }
                        }
                    }
                }
                2 -> Column(pageContent.verticalScroll(scroll[2])) {
                    val position = entry.position
                    val rules = entry.rules
                    for (choice in BookPosition.entries) {
                        Row(Modifier.fillMaxWidth().clickable { entry = entry.copy(position = choice) }.padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(choice.label, Modifier.weight(1f), fontSize = RowTextStyle.fontSize)
                            if (position == choice) Glyph(AppIcons.Check, "当前插入位置", IconSizes.Medium)
                        }
                    }
                    if (position == BookPosition.AtDepth) {
                        NumberField("插入深度", EntryIssue.Depth, rules.depth, "条") { entry = entry.copy(rules = rules.copy(depth = it)) }
                        MenuSetting("消息角色", rules.role.label) {
                            for (role in PromptRole.entries) Option(role.label, role == rules.role) { entry = entry.copy(rules = rules.copy(role = role)) }
                        }
                    }
                    if (position == BookPosition.Outlet) {
                        AppTextField(rules.outlet, { entry = entry.copy(rules = rules.copy(outlet = it)) },
                            Modifier.fillMaxWidth().focusRequester(focus.getValue(EntryIssue.Outlet)),
                            label = { Text("插槽名称") }, singleLine = true)
                        Text("{{outlet::${rules.outlet}}}", style = NoteTextStyle)
                    }
                    AppTextField(order, { order = it }, Modifier.fillMaxWidth().focusRequester(focus.getValue(EntryIssue.Order)).padding(vertical = 10.dp),
                        label = { Text("插入顺序") }, placeholder = { Text("数字小的在前，留空排在最后") },
                        trailingIcon = { if (order.isNotEmpty()) TextButton({ order = "" }) { Text("清空") } },
                        singleLine = true, isError = issue == EntryIssue.Order, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            }
        }
    }
    if (deleting) {
        fun dismiss() {
            deleting = false
            deleteFailed = false
        }
        PanelDialog(onDismissRequest = ::dismiss,
            title = { Text(if (deleteFailed) "删除失败，请重试" else "删除「${entry.title.ifBlank { "未命名条目" }}」？") },
            confirmButton = { TextButton({
                saver.delete({ state.saveEntry(book.id, index, null) }, { dismiss(); removed(index) }) { deleteFailed = true }
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(::dismiss) { Text("取消") } })
    }
}

@Composable
private fun KeyField(
    label: String, words: List<String>, pending: String, edit: (String) -> Unit,
    modifier: Modifier, change: (List<String>) -> Unit
) {
    val focus = LocalFocusManager.current
    fun add() {
        change(words.withPending(pending))
        edit("")
    }
    Row(Modifier.padding(vertical = Spacing.Xs.size), verticalAlignment = Alignment.CenterVertically) {
        AppTextField(pending, edit, modifier.weight(1f), singleLine = true, label = { Text(label) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add(); focus.clearFocus() }))
        IconButton(::add, enabled = pending.isNotBlank()) { Glyph(AppIcons.Plus, "添加$label") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
        for (word in words) InputChip(false, { change(words - word) }, label = { Text("$word  ×") })
    }
}
