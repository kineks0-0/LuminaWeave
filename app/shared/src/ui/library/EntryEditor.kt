package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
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
import io.github.kineks0_0.luminaweave.ui.settings.NumberSetting
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.ui.components.LockedSwitch
import io.github.kineks0_0.luminaweave.ui.components.inputBackground
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.components.MenuSetting
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun EntryEditor(state: AppState, book: WorldBook, index: Int, close: () -> Unit) {
    val existing = book.entries.getOrNull(index)
    var entry by remember { mutableStateOf(existing ?: WorldEntry()) }
    var expanded by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    var placing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var keyword by remember { mutableStateOf("") }
    var secondary by remember { mutableStateOf("") }
    var depth by remember { mutableStateOf(entry.scanDepth?.toString().orEmpty()) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    // 直接点保存也提交输入框内的词，收起后的规则摘要与保存结果相同。
    val draft = entry.copy(
        title = entry.title.trim(), keys = entry.keys.withPending(keyword),
        secondaryKeys = entry.secondaryKeys.withPending(secondary), scanDepth = depth.toIntOrNull()
    )
    val validDepth = depth.isEmpty() || draft.scanDepth != null
    val active = entry.enabled && entry.unsupported == null
    val valid = entry.title.isNotBlank() && entry.text.isNotBlank() && (!active || draft.invalidKey == null) &&
        (entry.constant || (validDepth && (!active || draft.keys.isNotEmpty())))
    fun save(value: WorldEntry?) {
        val entries = book.entries.toMutableList()
        if (value == null) entries.removeAt(index)
        else if (existing == null) entries.add(value)
        else entries[index] = value
        scope.launch {
            if (state.saveBook(book.copy(entries = entries))) close()
        }
    }
    DetailPage(book.title, { if (!state.saving) close() }, {
        TextButton({ save(draft) }, enabled = valid && !state.saving) {
            Text("保存", fontSize = RowTextStyle.fontSize)
        }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(entry.title, { entry = entry.copy(title = it) },
                Modifier.weight(1f).padding(top = 10.dp).inputBackground(RoundedCornerShape(PanelRadius))
                    .padding(horizontal = 16.dp, vertical = 12.dp).semantics { contentDescription = "条目名称" },
                singleLine = true, cursorBrush = SolidColor(Ink), textStyle = EntryTitleStyle.copy(color = Ink)) { field ->
                Box {
                    if (entry.title.isEmpty()) Text("条目名称", color = Muted, fontSize = EntryTitleStyle.fontSize)
                    field()
                }
            }
            if (existing != null) IconButton({ deleting = true }) { Glyph(AppIcons.Delete, "删除条目", 20) }
        }
        BasicTextField(entry.text, { entry = entry.copy(text = it) },
            Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp).inputBackground().padding(16.dp)
                .onFocusChanged { if (it.isFocused) expanded = false }
                .semantics { contentDescription = "条目正文" },
            cursorBrush = SolidColor(Ink), textStyle = EditorTextStyle) { field ->
            Box(Modifier.fillMaxSize()) {
                if (entry.text.isEmpty()) Text("条目正文", color = Muted, fontSize = EditorTextStyle.fontSize)
                field()
            }
        }
        if (state.storageFailed) Text("保存失败，请检查本地存储", color = MaterialTheme.colorScheme.error)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().clickable { focus.clearFocus(); placing = true }.padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("插入设置", fontWeight = Title, fontSize = RowTextStyle.fontSize)
            Text(entry.placement.ifEmpty { "默认" }, Modifier.weight(1f).padding(horizontal = 12.dp),
                color = Muted, fontSize = NoteTextStyle.fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Glyph(AppIcons.ChevronRight, size = 18)
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded; focus.clearFocus() }.padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("触发条件", fontWeight = Title, fontSize = RowTextStyle.fontSize)
            val status = when {
                entry.unsupported != null -> ""
                entry.enabled -> "已启用 · "
                else -> "已停用 · "
            }
            Text(if (expanded) "" else status + draft.trigger, Modifier.weight(1f).padding(horizontal = 12.dp),
                color = Muted, fontSize = NoteTextStyle.fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DisclosureArrow(expanded)
        }
        Expandable(expanded, Modifier.heightIn(max = 510.dp).verticalScroll(rememberScrollState())) {
            entry.unsupported?.let { Text("已停用 · $it", color = Muted) }
                ?: entry.originalRule?.takeIf { it != draft.trigger }?.let { Text("导入时 · $it", color = Muted) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("启用条目", Modifier.weight(1f))
                if (entry.unsupported != null) LockedSwitch(entry.enabled)
                else Switch(entry.enabled, { entry = entry.copy(enabled = it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("触发方式", Modifier.weight(1f))
                FilterChip(entry.constant && entry.unsupported == null, {
                    entry = entry.copy(constant = true, unsupported = null)
                }, { Text("常驻") }, enabled = entry.canChangeTrigger)
                FilterChip(!entry.constant && entry.unsupported == null, {
                    entry = entry.copy(constant = false, unsupported = null)
                }, { Text("关键词") }, enabled = entry.canChangeTrigger)
            }
            if (!entry.constant && entry.unsupported == null) {
                KeyField("主关键词", entry.keys, keyword, { keyword = it }) { entry = entry.copy(keys = it) }
                KeyField("附加关键词", entry.secondaryKeys, secondary, { secondary = it }) {
                    entry = entry.copy(secondaryKeys = it)
                }
                if (draft.secondaryKeys.isNotEmpty()) {
                    MenuSetting("附加条件", entry.condition.label) {
                        for (condition in KeyCondition.entries) {
                            Option(condition.label, condition == entry.condition) { entry = entry.copy(condition = condition) }
                        }
                    }
                }
                val modes = mapOf(null to "自动识别 /正则/", false to "普通文本", true to "正则表达式")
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
                AppTextField(depth, { if (it.all(Char::isDigit)) depth = it }, Modifier.fillMaxWidth(),
                    label = { Text(if (depth.isEmpty()) "扫描深度 · 跟随全局 ${state.library.scanDepth} 条" else "扫描深度（条）") },
                    trailingIcon = { if (depth.isNotEmpty()) TextButton({ depth = "" }) { Text("清空") } },
                    singleLine = true, isError = !validDepth, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                AppTextField(sample, { sample = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("测试文本") })
                if (sample.isNotBlank() && draft.invalidKey == null) {
                    val test = draft.copy(enabled = true, text = "测试", rules = draft.rules.copy(
                        delay = 0, probability = 100.0, recursionOnly = false))
                    val chat = state.currentOrNull?.draftPlan?.input
                    val result = ChatComponents.worldBooks.evaluate(PromptInput(turn = sample, story = chat?.story,
                        role = chat?.role?.takeIf { chat.settings.character }, persona = chat?.user, scripts = emptyList(),
                        books = listOf(book.copy(entries = listOf(test))), scanDepth = state.library.scanDepth), debug = true)
                    Text(result.traces.single().reason, style = NoteTextStyle)
                }
            }
            if (entry.unsupported == null) {
                Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = RowPadding),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("高级触发", Modifier.weight(1f))
                    DisclosureArrow(advanced)
                }
                Expandable(advanced) {
                    val rules = entry.rules
                    NumberSetting("触发概率", rules.probability.toInt(), 0, "%") {
                        entry = entry.copy(rules = rules.copy(probability = it.coerceAtMost(100).toDouble()))
                    }
                    NumberSetting("延迟触发", rules.delay, 0, "轮") { entry = entry.copy(rules = rules.copy(delay = it)) }
                    NumberSetting("持续生效", rules.sticky, 0, "轮") { entry = entry.copy(rules = rules.copy(sticky = it)) }
                    NumberSetting("冷却", rules.cooldown, 0, "轮") { entry = entry.copy(rules = rules.copy(cooldown = it)) }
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
                        NumberSetting("组内权重", rules.weight, 0, "") { entry = entry.copy(rules = rules.copy(weight = it)) }
                        CheckRow("组内优先", rules.priority) { entry = entry.copy(rules = rules.copy(priority = it)) }
                    }
                }
            }
        }
    }
    if (placing) PlacementSheet(entry, { placing = false }) { entry = it }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除「${existing?.title}」？") },
        confirmButton = { TextButton({ deleting = false; save(null) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("取消") } })
}

@Composable
private fun PlacementSheet(entry: WorldEntry, close: () -> Unit, change: (WorldEntry) -> Unit) {
    var position by remember { mutableStateOf(entry.position) }
    var rules by remember { mutableStateOf(entry.rules) }
    var order by remember { mutableStateOf(entry.insertionOrder?.toString()?.removeSuffix(".0").orEmpty()) }
    val value = order.toDoubleOrNull()?.takeIf { it.isFinite() }
    val valid = (order.isBlank() || value != null) && (position != BookPosition.Outlet || rules.outlet.isNotBlank())
    CardSheet("插入设置", close, {
        TextButton({
            change(entry.copy(position = position, insertionOrder = value, rules = rules))
            close()
        }, enabled = valid) { Text("完成") }
    }) {
        for (choice in BookPosition.entries) {
            Row(Modifier.fillMaxWidth().clickable { position = choice }.padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(choice.label, Modifier.weight(1f), fontSize = RowTextStyle.fontSize)
                if (position == choice) Glyph(AppIcons.Check, "当前插入位置", 20)
            }
        }
        if (position == BookPosition.AtDepth) {
            NumberSetting("插入深度", rules.depth, 0) { rules = rules.copy(depth = it) }
            MenuSetting("消息角色", rules.role.label) {
                for (role in PromptRole.entries) Option(role.label, role == rules.role) { rules = rules.copy(role = role) }
            }
        }
        if (position == BookPosition.Outlet) {
            AppTextField(rules.outlet, { rules = rules.copy(outlet = it) }, Modifier.fillMaxWidth(),
                label = { Text("插槽名称") }, singleLine = true)
            Text("{{outlet::${rules.outlet}}}", style = NoteTextStyle)
        }
        AppTextField(order, { order = it }, Modifier.fillMaxWidth().padding(vertical = 10.dp),
            label = { Text("插入顺序") }, placeholder = { Text("数字小的在前，留空排在最后") },
            trailingIcon = { if (order.isNotEmpty()) TextButton({ order = "" }) { Text("清空") } },
            singleLine = true, isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
}

private fun List<String>.withPending(text: String) =
    if (text.isBlank() || text.trim() in this) this else this + text.trim()

@Composable
private fun KeyField(
    label: String, words: List<String>, pending: String, edit: (String) -> Unit, change: (List<String>) -> Unit
) {
    val focus = LocalFocusManager.current
    fun add() {
        change(words.withPending(pending))
        edit("")
    }
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AppTextField(pending, edit, Modifier.weight(1f), singleLine = true, label = { Text(label) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add(); focus.clearFocus() }))
        IconButton(::add, enabled = pending.isNotBlank()) { Glyph(AppIcons.Plus, "添加$label") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (word in words) InputChip(false, { change(words - word) }, label = { Text("$word  ×") })
    }
}
