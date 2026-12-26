package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.sdk.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun ReplyFormatPage(state: AppState, preset: PromptPreset, back: () -> Unit, update: (PromptSettings) -> Unit) {
    val host = state.plugins.native
    val settings = state.library.settingsFor(preset)
    val enabled = settings.blocks.none { it.type == BlockType.Format && !it.enabled }
    val chat = state.currentOrNull
    DetailPage("回复格式要求", back) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SwitchRow("启用插件输出", enabled) { value ->
                update(settings.copy(blocks = settings.blocks.filterNot { it.type == BlockType.Format } +
                    PromptBlock(BlockType.Format, value)))
            }
            if (!enabled) return@Column
            for (plugin in nativePlugins.values.filterIsInstance<OutputPlugin>()) key(plugin.id) {
                val storage = host.storage(plugin.id)
                val timing = if (plugin is MemoryPlugin) host.timing(plugin.id, preset.id) else null
                val mode = host.mode(plugin.id, preset.id)
                val separate = timing == Timing.Turn || timing == Timing.Periodic
                val modes = if (separate) listOf(OutputMode.Independent, OutputMode.Off) else OutputMode.entries
                val selected = if (separate && mode == OutputMode.Main) OutputMode.Independent else mode
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text(plugin.name, style = SubheadingStyle)
                if (timing != null) {
                    var picking by remember { mutableStateOf(false) }
                    PanelRow(AppIcons.Sliders, "提取时机", timing.label) { picking = true }
                    if (picking) CardSheet("提取时机", { picking = false }) {
                        for (value in Timing.entries) PanelRow(AppIcons.Document, value.label, selected = timing == value) {
                            storage.put("timing:${preset.id}", value.name)
                            picking = false
                        }
                    }
                    if (timing == Timing.Periodic) NumberSetting("新消息数", storage.get("interval:${preset.id}")?.toIntOrNull() ?: 10, 1) {
                        storage.put("interval:${preset.id}", it.toString())
                    }
                }
                SegmentedTabs(modes.indexOf(selected), modes.size.toFloat()) {
                    for (value in modes) SegmentTab(if (timing == Timing.Summary && value == OutputMode.Main)
                        "随摘要生成" else value.label, selected == value) { storage.put("mode:${preset.id}", value.name) }
                }
                val judge = timing == Timing.Decide && mode == OutputMode.Main
                if (judge) SwitchRow("先判断，再单独提取", storage.get("judge:${preset.id}") == "true") {
                    storage.put("judge:${preset.id}", it.toString())
                }
                if (selected == OutputMode.Independent || judge && storage.get("judge:${preset.id}") == "true") {
                    IndependentModel(state, storage, preset.id)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("当前会话预览", style = SubheadingStyle)
            val preview = chat?.let {
                listOf(state.plugins.prompt(it)?.format.orEmpty(),
                    host.plan(it, it.active, it.messages, it.draft.trim(), preset.id).format).filter { text -> text.isNotBlank() }.joinToString("\n")
            }
            Text(preview?.ifBlank { "本轮无需额外格式" } ?: "暂无会话", style = RowTextStyle)
        }
    }
}

@Composable
internal fun IndependentModel(
    state: AppState, storage: PluginStorage, preset: String, title: String = "独立模型",
    hint: String = "独立请求可能产生额外费用"
) {
    var picking by remember { mutableStateOf(false) }
    val key = "model:$preset"
    val model = storage.get(key).orEmpty()
    val follow = if (preset == "judge") "跟随全局" else "跟随快速模型"
    val label = if (model.isBlank()) follow else state.library.name(model) ?: "请重新选择"
    PanelRow(AppIcons.Sliders, title, label) { picking = true }
    Text(hint, style = NoteTextStyle)
    if (picking) CardSheet(title, { picking = false }) {
        PanelRow(AppIcons.Document, follow, selected = model.isBlank()) {
            storage.put(key, "")
            picking = false
        }
        ConfiguredModels(state.library, model, accepts = { it.modalities.chat || (preset == "judge" && it.modalities.decisions) }) { _, config ->
            storage.put(key, config.id)
            picking = false
        }
    }
}

@Composable
internal fun MemoryPanel(state: AppState) {
    val host = state.plugins.native
    val chat = state.current
    val scope = rememberCoroutineScope()
    val selection = host.selection(chat.id)
    val options = listOf("" to "跟随全局", "off" to "关闭") + host.providers.map { it.id to it.name }
    var choosing by remember { mutableStateOf(false) }
    PanelRow(AppIcons.Document, "长期记忆", options.find { it.first == selection }?.second ?: "不可用") { choosing = true }
    if (choosing) CardSheet("长期记忆", { choosing = false }) {
        for ((id, name) in options) PanelRow(AppIcons.Document, name, selected = selection == id) {
            host.select(chat.id, id)
            choosing = false
        }
    }
    val provider = host.provider(chat) ?: return
    val path = chat.messages.toList()
    provider.Panel(host.session(provider, chat, chat.active, path))
    val log = host.log(chat)
    val facts = log.at(path)
    var editing by remember(chat, path) { mutableStateOf<Fact?>(null) }
    var text by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    TextButton({ expanded = !expanded }) { Text("${provider.name} · ${facts.size} 条") }
    if (expanded) {
        for (fact in facts) Row {
            Text(fact.content, Modifier.weight(1f).clickable { editing = fact; text = fact.content }.padding(vertical = 10.dp))
            TextButton({ scope.launch { log.append(path, listOf(Change(fact.id, null))) } }, enabled = !chat.busy) { Text("遗忘") }
        }
        if (path.isNotEmpty() && !chat.busy) {
            AppTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(if (editing == null) "新增记忆" else "修改记忆") })
            Row {
                if (editing != null) TextButton({ editing = null; text = "" }) { Text("取消") }
                TextButton({
                    val change = Change(editing?.id, text.trim())
                    scope.launch { log.append(path, listOf(change)) }
                    editing = null
                    text = ""
                }, enabled = text.isNotBlank()) { Text("保存") }
            }
        }
    }
}
