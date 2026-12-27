package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.*
import io.github.kineks0_0.luminaweave.sdk.ChatPlugin
import io.github.kineks0_0.luminaweave.sdk.MemoryPlugin
import io.github.kineks0_0.luminaweave.ui.settings.MemoryPanel
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.PluginPreview
import io.github.kineks0_0.luminaweave.app.plugins.previewRequest
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.ui.art.ArtGroups
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChatPluginsPanel(state: AppState, back: () -> Unit) {
    PanelTitle("会话插件", back)
    val chat = state.current
    val plugins = state.plugins
    val scope = rememberCoroutineScope()
    var diagnosing by remember(chat) { mutableStateOf(false) }
    SettingsLink("角色卡诊断") { diagnosing = true }
    if (diagnosing) CardDiagnostics(state) { diagnosing = false }
    if (chat.tavernEnabled && chat.role.tavernScripts.isNotEmpty()) {
        Text("角色卡脚本", style = SubheadingStyle)
        val allowed = plugins.cardPermission(chat.role.id) == true
        SwitchRow("启用酒馆助手脚本", allowed) { plugins.allowCardScripts(chat.role.id, it) }
        if (!allowed) Text("脚本可自动修改和发送消息、调用模型，可能产生费用。", style = NoteTextStyle)
        if (allowed) for (item in chat.role.tavernHelper.items) {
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
        if (session != null && session.active()) {
            for ((script, names) in session.buttons) for (name in names) {
                OutlinedButton({ session.click(script, name) }, enabled = !chat.busy) { Text(name) }
            }
        }
        if (supportsWebPanels && WebDependency.Helper in state.webPreferences.dependencies &&
            session != null && session.active() && session.scripts.any { it.browser }) {
            OutlinedButton({
                state.panel = null
                session.showVariables = false
                session.panelFullscreen = true
            }) { Text("打开脚本面板") }
        }
        state.tavern.error?.let { Text(it, style = NoteTextStyle, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(GroupSpacing))
    }
    if (plugins.mvuEnabled(chat)) {
        var settings by remember(chat) { mutableStateOf(false) }
        PanelRow(AppIcons.Sliders, "MVU 变量更新", if (chat.separateMvu) "额外模型解析" else "随回复更新") { settings = true }
        if (settings) io.github.kineks0_0.luminaweave.ui.settings.MvuSheet(state) { settings = false }
    }
    if (plugins.native.providers.isNotEmpty()) MemoryPanel(state)
    for (plugin in plugins.chatPlugins.filterNot { it.native is MemoryPlugin }) key(chat.id, plugin.id) {
        val choices = listOf(null, true, false)
        val selected = choices.indexOf(plugins.overrideFor(plugin, chat))
        val default = if (plugin.defaultEnabled) "开" else "关"
        var saving by remember { mutableStateOf(false) }
        Text(plugin.name, style = SubheadingStyle)
        if (plugin.id == ArtPluginId) {
            ArtGroups(state, plugin, session = true)
        } else SegmentedTabs(selected, 3f) {
            listOf("跟随默认 · $default", "开启", "关闭").forEachIndexed { index, label ->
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
        if (plugin.id == "luminaweave.mvu" && chat.tavernEnabled) Text("酒馆兼容已联动启用引擎", style = NoteTextStyle)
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
        Spacer(Modifier.height(GroupSpacing))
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
