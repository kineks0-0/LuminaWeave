package io.github.kineks0_0.luminaweave.ui.library.script

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.presetScripts
import io.github.kineks0_0.luminaweave.domain.regex.scripts
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import io.github.kineks0_0.luminaweave.platform.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

@Composable
internal fun ScriptLibrary(state: AppState) {
    val library = state.library
    var source by rememberSaveable { mutableStateOf(ScriptSource.Global) }
    SegmentedTabs(source.ordinal, ScriptSource.entries.size.toFloat()) {
        for (item in ScriptSource.entries) {
            SegmentTab(item.label, source == item) { source = item }
        }
    }
    if (source == ScriptSource.Global) {
        ScriptShelf("全局正则", library.globalScripts) { state.updateScripts(it) }
        return
    }
    var query by rememberSaveable(source) { mutableStateOf("") }
    SearchRow("搜索${source.label}", query, { query = it })
    val search = query.trim()
    if (source == ScriptSource.Character) {
        val roles = library.roles.filter { it.title.contains(search, ignoreCase = true) }
        if (roles.isEmpty()) Text("没有找到角色", color = Muted)
        LazyColumn {
            items(roles, key = { it.id }) { role ->
                val count by produceState<Int?>(null, role) {
                    value = withContext(Dispatchers.IO) { role.scripts.size }
                }
                PanelRow(AppIcons.User, role.title, count?.let { "$it 条" }.orEmpty()) {
                    state.scriptOwner = ScriptOwner(ScriptSource.Character, role.id)
                }
            }
        }
    } else {
        val presets = library.presets.filter { it.title.contains(search, ignoreCase = true) }
        if (presets.isEmpty()) Text("没有找到预设", color = Muted)
        LazyColumn {
            items(presets, key = { it.id }) { preset ->
                PanelRow(AppIcons.Sliders, preset.title, "${library.settingsFor(preset).scripts.size} 条") {
                    state.scriptOwner = ScriptOwner(ScriptSource.Preset, preset.id)
                }
            }
        }
    }
}

@Composable
internal fun ScriptPage(state: AppState, owner: ScriptOwner) {
    val library = state.library
    val (title, rules) = when (owner.source) {
        ScriptSource.Character -> library.role(owner.id).let { it.title to it.scripts }
        ScriptSource.Preset -> library.presets.first { it.id == owner.id }.let { it.title to library.settingsFor(it).scripts }
        ScriptSource.Global -> "全局正则" to library.globalScripts
    }
    DetailPage("${owner.source.label}正则", { state.scriptOwner = null }) {
        if (state.storageFailed) Text("保存失败，请检查本地存储", color = MaterialTheme.colorScheme.error)
        ScriptShelf(title, rules) { state.updateScripts(it, owner) }
    }
}

@Composable
internal fun ScriptShelf(
    title: String, rules: List<RegexScript>, scroll: LazyListState = rememberLazyListState(),
    update: (List<RegexScript>) -> Unit
) {
    var editing by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val export = rememberJsonSaver { error = "导出失败" }
    val pick = rememberFilePicker(FileKind.Json) { bytes ->
        val scripts = runCatching {
            val root = Json.parseToJsonElement(requireNotNull(bytes).decodeToString().removePrefix("\uFEFF"))
            if (root is JsonObject && "findRegex" !in root && "find_regex" !in root) root.presetScripts() else root.scripts()
        }.getOrNull()
        if (scripts.isNullOrEmpty()) error = "未识别到正则规则"
        else {
            val ids = rules.mapTo(mutableSetOf()) { it.id }
            update(rules + scripts.map { if (ids.add(it.id)) it else it.copy(id = Uuid.random().toString()) })
            error = null
        }
    }
    fun change(index: Int, script: RegexScript) {
        update(rules.toMutableList().apply { if (index == size) add(script) else set(index, script) })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontWeight = Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(pick) { Text("导入") }
        TextButton({ export(title, rules.scriptsJson().toString()) }, enabled = rules.isNotEmpty()) { Text("导出") }
        IconButton({ editing = rules.size }) { Glyph(AppIcons.Plus, "新建正则") }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (rules.isEmpty()) Text("暂无正则", Modifier.padding(vertical = RowPadding), color = Muted)
    LazyColumn(state = scroll) {
        itemsIndexed(rules) { index, script ->
            var menu by remember(script.id) { mutableStateOf(false) }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { editing = index }.padding(vertical = Spacing.Sm.size),
                verticalAlignment = Alignment.CenterVertically) {
                val reason = script.error
                if (reason != null) Box(Modifier.weight(1f)) {
                    UnsupportedRow(script.name, reason, script.enabled)
                } else {
                    Text(script.name, Modifier.weight(1f), style = RowTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SwitchControl("启用${script.name}", script.enabled) { change(index, script.copy(enabled = it)) }
                }
                Box {
                    MoreButton("管理正则") { menu = true }
                    PopupMenu(menu, { menu = false }) {
                        ActionItem("上移", enabled = index > 0) {
                            update(rules.toMutableList().apply { add(index - 1, removeAt(index)) })
                        }
                        ActionItem("下移", enabled = index < rules.lastIndex) {
                            update(rules.toMutableList().apply { add(index + 1, removeAt(index)) })
                        }
                        ActionItem("复制", AppIcons.Copy) {
                            change(rules.size, script.copy(id = Uuid.random().toString(), name = "${script.name} 副本"))
                        }
                        ActionItem("导出") { export(script.name, listOf(script).scriptsJson().first().toString()) }
                        ActionItem("删除", AppIcons.Delete, destructive = true) { deleting = index }
                    }
                }
            }
        }
    }
    editing?.let { index ->
        ScriptEditor(rules.getOrNull(index), { editing = null }) {
            change(index, it)
            editing = null
        }
    }
    deleting?.let { i ->
        PanelDialog(onDismissRequest = { deleting = null }, title = { Text("删除「${rules[i].name}」？") },
            confirmButton = { TextButton({
                deleting = null
                update(rules.toMutableList().apply { removeAt(i) })
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
}

@Composable
private fun ScriptEditor(original: RegexScript?, close: () -> Unit, save: (RegexScript) -> Unit) {
    var rule by remember { mutableStateOf(original ?: RegexScript()) }
    var advanced by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    CardSheet(if (original == null) "新建正则" else "编辑正则", close, {
        TextButton({ save(rule.copy(name = rule.name.trim(), trim = rule.trim.filter { it.isNotEmpty() })) }, enabled = rule.name.isNotBlank() && rule.error == null) {
            Text("保存")
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
            AppTextField(rule.name, { rule = rule.copy(name = it) }, Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("名称") })
            AppTextField(rule.find, { rule = rule.copy(find = it) }, Modifier.fillMaxWidth(),
                label = { Text("查找表达式") }, placeholder = { Text("/表达式/gi") })
            AppTextField(rule.replace, { rule = rule.copy(replace = it) }, Modifier.fillMaxWidth(),
                label = { Text("替换为") }, placeholder = { Text("留空则删除匹配内容") })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (target in Target.entries) {
                    val selected = target.code in rule.targets
                    FilterChip(selected, {
                        rule = rule.copy(targets = if (selected) rule.targets - target.code else rule.targets + target.code)
                    }, { Text(target.label) })
                }
            }
            val scope = if (rule.markdownOnly == rule.promptOnly) 0 else if (rule.markdownOnly) 1 else 2
            val scopes = listOf("展示和提示词", "仅展示", "仅提示词")
            MenuSetting("作用范围", scopes[scope]) {
                scopes.forEachIndexed { i, name ->
                    Option(name, scope == i) { rule = rule.copy(markdownOnly = i == 1, promptOnly = i == 2) }
                }
            }
            Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically) {
                Text("高级设置", Modifier.weight(1f))
                DisclosureArrow(advanced)
            }
            Expandable(advanced) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    DepthField("最小深度", rule.minDepth) { rule = rule.copy(minDepth = it) }
                    DepthField("最大深度", rule.maxDepth) { rule = rule.copy(maxDepth = it) }
                }
                val modes = listOf("不展开", "直接展开", "展开并转义")
                MenuSetting("查找中的宏", modes.getOrElse(rule.substitute) { "不展开" }) {
                    modes.forEachIndexed { i, name ->
                        Option(name, i == rule.substitute) { rule = rule.copy(substitute = i) }
                    }
                }
                AppTextField(rule.trim.joinToString("\n"), { rule = rule.copy(trim = it.lines()) },
                    Modifier.fillMaxWidth(), label = { Text("从捕获内容剔除，每行一项") })
            }
            if (rule.find.isNotEmpty()) rule.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            AppTextField(sample, { sample = it }, Modifier.fillMaxWidth(), label = { Text("测试文本") })
            if (sample.isNotEmpty() && rule.error == null) {
                val result = remember(rule, sample) { rule.transform(sample) { expandNames(it, "角色", "用户") } }
                Text(result.ifEmpty { "（空）" }, Modifier.padding(bottom = RowPadding))
            }
        }
    }
}

@Composable
private fun RowScope.DepthField(label: String, value: Int?, change: (Int?) -> Unit) {
    AppTextField(value?.toString().orEmpty(), {
        if (it.isEmpty() || it.toIntOrNull() != null) change(it.toIntOrNull())
    }, Modifier.weight(1f), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
