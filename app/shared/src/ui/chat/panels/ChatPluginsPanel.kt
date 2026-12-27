package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.PluginPreview
import io.github.kineks0_0.luminaweave.app.plugins.previewRequest
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.plugins.Galgame
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.sdk.ChatPlugin
import io.github.kineks0_0.luminaweave.sdk.MemoryPlugin
import io.github.kineks0_0.luminaweave.ui.art.ArtGroups
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.settings.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.settings.MvuSheet
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChatPluginsPanel(
    state: AppState, expanded: MutableSet<String> = remember(state.current.id) { mutableStateSetOf() }, back: () -> Unit
) {
    PanelTitle("会话插件", back)
    val chat = state.current
    val plugins = state.plugins
    if (chat.tavernEnabled && chat.role.tavernScripts.isNotEmpty()) ScriptSettings(state, preset = false)
    if (chat.tavernEnabled && chat.presetHelper.scripts.isNotEmpty()) ScriptSettings(state, preset = true)
    var diagnosing by remember(chat) { mutableStateOf(false) }
    SettingsLink("角色卡诊断", icon = AppIcons.Search) { diagnosing = true }
    if (diagnosing) CardDiagnostics(state) { diagnosing = false }

    val entries = plugins.chatPlugins
    val mvu = entries.find { it.native === MvuPlugin }
    val engine = plugins.mvuEnabled(chat)
    val hasMemory = plugins.native.providers.isNotEmpty()
    if (entries.isEmpty() && !engine && !hasMemory) return
    HorizontalDivider(Modifier.padding(vertical = Spacing.Sm.size))
    if (engine || mvu != null) MvuEntry(state, mvu, engine)
    if (hasMemory) MemoryPanel(state)
    for (plugin in entries.filterNot { it === mvu || it.native is MemoryPlugin }) key(chat.id, plugin.id) {
        val active = plugins.active(plugin, chat)
        val status = when {
            plugin.id == ArtPluginId -> if (active) "自动插图已开" else "自动插图已关"
            !active -> "已关闭"
            plugin.native === Galgame -> {
                val selected = plugins.selected(chat)
                when {
                    selected == null -> "普通对话"
                    selected.plugin == plugin -> selected.label
                    else -> "未使用"
                }
            }
            else -> "已开启"
        }
        if (plugin.id == ArtPluginId || plugin.native === Galgame) {
            val open = plugin.id in expanded
            val icon = if (plugin.id == ArtPluginId) AppIcons.Camera else AppIcons.Book
            SettingsLink(plugin.name, if (open) "" else status, icon, expanded = open) {
                if (open) expanded.remove(plugin.id) else expanded.add(plugin.id)
            }
            Expandable(open, Modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(PanelRadius))
                .padding(horizontal = Spacing.Md.size, vertical = Spacing.Xs.size)) {
                if (plugin.id == ArtPluginId) ArtGroups(state, plugin, session = true)
                else PluginSettings(state, plugin)
            }
        } else {
            var show by remember { mutableStateOf(false) }
            SettingsLink(plugin.name, status, AppIcons.Grid) { show = true }
            if (show) CardSheet(plugin.name, { show = false }) { PluginSettings(state, plugin) }
        }
    }
}

@Composable
private fun ScriptSettings(state: AppState, preset: Boolean) {
    val chat = state.current
    val plugins = state.plugins
    val scope = rememberCoroutineScope()
    val title = if (preset) "预设脚本" else "角色卡脚本"
    val helper = if (preset) chat.presetHelper else chat.role.tavernHelper
    var show by remember(chat, chat.preset.id) { mutableStateOf(false) }
    val allowed = if (preset) plugins.presetPermission(chat.preset.id) else plugins.cardPermission(chat.role.id) == true
    SettingsLink(title, if (allowed) "已开启" else "已关闭", AppIcons.List) { show = true }
    if (show) CardSheet(title, { show = false }) {
        SwitchRow("启用酒馆助手脚本", allowed) {
            if (preset) plugins.allowPresetScripts(chat.preset.id, it) else plugins.allowCardScripts(chat.role.id, it)
        }
        if (!allowed) Text("脚本可自动修改和发送消息、调用模型，可能产生费用。", style = NoteTextStyle)
        if (allowed) for (item in helper.items) {
            if (item.parents.any { !plugins.itemEnabled(chat, it) }) continue
            Column(Modifier.padding(start = Spacing.Lg.size * item.parents.size)) {
                val label = if (item is TavernFolder) "目录 · ${item.name}" else item.name
                SwitchRow(label, plugins.itemEnabled(chat, item)) { enabled ->
                    scope.launch { plugins.setScriptEnabled(chat, item, enabled) }
                }
                if (item is TavernScript && item.info.isNotBlank()) Text(item.info, style = NoteTextStyle)
            }
        }
        val session = state.tavern.session
        val scripts = session?.scripts.orEmpty().filter { it.preset == preset }
        if (session != null && session.active()) {
            for ((script, names) in session.buttons) if (scripts.any { it.id == script }) for (name in names) {
                OutlinedButton({ session.click(script, name) }, enabled = !chat.busy) { Text(name) }
            }
        }
        if (supportsWebPanels && WebDependency.Helper in state.webPreferences.dependencies &&
            session != null && session.active() && scripts.any { it.browser }) {
            OutlinedButton({
                state.panel = null
                session.showVariables = false
                session.panelFullscreen = true
            }) { Text("打开脚本面板") }
        }
        state.tavern.error?.let { Text(it, style = NoteTextStyle, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun MvuEntry(state: AppState, plugin: PluginPackage?, engine: Boolean) {
    val chat = state.current
    val mode = if (chat.separateMvu) "额外模型解析" else "随回复更新"
    var show by remember(chat) { mutableStateOf(false) }
    var settings by remember(chat) { mutableStateOf(false) }
    SettingsLink("MVU", if (engine) mode else "已关闭", AppIcons.Sliders) {
        if (plugin == null) settings = true else show = true
    }
    if (show && plugin != null) CardSheet("MVU", { show = false }) {
        if (engine) SettingsLink("变量更新", mode, AppIcons.Sliders) { settings = true }
        Text(plugin.name, style = SubheadingStyle)
        PluginSettings(state, plugin)
    }
    if (settings) MvuSheet(state) { settings = false }
}

@Composable
private fun PluginSettings(state: AppState, plugin: PluginPackage) {
    val chat = state.current
    val plugins = state.plugins
    val scope = rememberCoroutineScope()
    val choices = listOf(null, true, false)
    val selected = choices.indexOf(plugins.overrideFor(plugin, chat))
    val default = if (plugin.defaultEnabled) "开" else "关"
    var saving by remember { mutableStateOf(false) }
    SegmentedTabs(selected, 3f) {
        listOf("默认 · $default", "开启", "关闭").forEachIndexed { index, label ->
            SegmentTab(label, selected == index, enabled = !saving) {
                if (selected != index) scope.launch {
                    saving = true
                    try {
                        plugins.setOverride(plugin, chat, choices[index])
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }
    if (plugin.native === MvuPlugin && chat.tavernEnabled) Text("酒馆兼容已联动启用引擎", style = NoteTextStyle)
    val runtime = plugins.runtime(plugin)
    if (plugins.active(plugin, chat)) {
        plugin.native?.let { it.Panel(plugins.native.session(it, chat, chat.active, chat.messages.toList())) }
        if (plugin.requests.isNotEmpty()) key(plugin, chat.active) { PluginRequests(state, plugin) }
        if (plugin.native is ChatPlugin) {
            val modes = listOf(null, SelectedView(plugin, ViewSlot.Reply), SelectedView(plugin, ViewSlot.Chat))
            val selectedMode = modes.indexOf(plugins.selected(chat))
            val index = selectedMode.coerceAtLeast(0)
            val inactiveLabel = if (selectedMode < 0) "未使用" else "普通对话"
            SegmentedTabs(index, modes.size.toFloat()) {
                modes.forEachIndexed { i, view ->
                    SegmentTab(view?.label ?: inactiveLabel, i == index) {
                        if (i != index) plugins.select(chat, view)
                    }
                }
            }
        } else for ((slot, label) in plugin.views) {
            if (slot == ViewSlot.Home) continue
            val view = SelectedView(plugin, slot)
            SwitchRow(label, plugins.selected(chat) == view) {
                plugins.select(chat, if (it) view else null)
            }
        }
        if (runtime != null) {
            if ("manual" in plugin.sessionEvents) {
                TextButton({ runtime.session(chat.id, "manual") }, enabled = runtime.activeChat != chat.id) {
                    Text("刷新时间线")
                }
            }
            runtime.error(chat)?.let { Text(it, style = NoteTextStyle, color = MaterialTheme.colorScheme.error) }
            val titles = chat.messages.mapNotNull { it.extension(plugin.owner) }
            if (titles.isEmpty() && runtime.error(chat) == null) Text("暂无条目", style = SectionTextStyle)
            for (title in titles) Text(title, Modifier.padding(vertical = RowPadding), style = RowTextStyle)
        }
    }
}

@Composable
private fun PluginRequests(state: AppState, plugin: PluginPackage) {
    val chat = state.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<PluginPreview?>(null) }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun perform(action: suspend () -> Unit) {
        busy = true
        result = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ChatFailure) {
                result = e.hint
            } catch (e: Exception) {
                result = e.message?.lineSequence()?.firstOrNull() ?: "插件请求失败"
            } finally {
                busy = false
            }
        }
    }
    AppTextField(query, { query = it; preview = null; result = "" },
        Modifier.fillMaxWidth().padding(top = RowPadding), enabled = !busy, label = { Text("查询内容") })
    FlowRow {
        for ((id, label) in plugin.requests) {
            TextButton({
                preview = null
                perform { preview = state.plugins.previewRequest(plugin, chat, id, query) }
            }, enabled = !busy && query.isNotBlank()) { Text(label) }
        }
    }
    preview?.let { page ->
        for (part in page.result.parts) {
            val role = page.service?.protocol?.inputRole(part.role) ?: part.role
            Text("$role · ${part.source}", Modifier.padding(top = RowPadding), style = SectionTextStyle)
            Text(part.text, style = RowTextStyle)
        }
        val tokens = page.tokens
        val estimate = if (tokens.encoding == null) "约 " else ""
        val model = page.model
        Text("$estimate${state.library.tokenUnit.format(tokens.total)} · ${model?.modelId ?: "未配置聊天模型"}",
            Modifier.padding(vertical = RowPadding), style = SectionTextStyle)
        when {
            model == null -> Unit
            tokens.total > model.inputLimit -> Text("超出输入预算", style = NoteTextStyle)
            !plugin.allows(RequestModel) -> Text("插件未声明单独请求模型的能力", style = SectionTextStyle)
            else -> PrimaryButton({ perform { result = state.runPluginRequest(page) } }, enabled = !busy) {
                Text("发送插件请求")
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (result.isNotEmpty()) Text(result, Modifier.padding(top = RowPadding), style = RowTextStyle)
}
