package io.github.kineks0_0.luminaweave.ui.library.plugin

import androidx.compose.foundation.*
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import io.github.kineks0_0.luminaweave.sdk.MemoryPlugin
import io.github.kineks0_0.luminaweave.sdk.PluginStorage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.ui.art.ArtGroups
import io.github.kineks0_0.luminaweave.ui.settings.model.IndependentModel
import io.github.kineks0_0.luminaweave.ui.settings.TavernSettings
import io.github.kineks0_0.luminaweave.ui.settings.MvuLayoutSetting
import io.github.kineks0_0.luminaweave.data.local.plugin.readPluginArchive
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun PluginShelf(state: AppState) {
    val plugins = state.plugins
    val scope = rememberCoroutineScope()
    var candidate by remember { mutableStateOf<PluginPackage?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message?.lineSequence()?.firstOrNull() ?: "插件操作失败。"
            } finally {
                busy = false
            }
        }
    }
    val choose = rememberFilePicker(FileKind.Plugin) { bytes ->
        perform {
            candidate = withContext(Dispatchers.Default) {
                readPluginArchive(requireNotNull(bytes) { "无法读取插件包，请选择不超过 3 MiB 的 ZIP 文件。" })
            }
        }
    }
    val packages = listOfNotNull(plugins.frontend) + plugins.installed
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TextButton(choose, enabled = !busy, contentPadding = PaddingValues(vertical = 8.dp)) {
            Glyph(AppIcons.Upload)
            Text("从 ZIP 安装插件", Modifier.padding(start = IconGap))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        for (plugin in packages) key(plugin.id) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { selected = plugin.id }.padding(vertical = RowPadding)) {
                    Text(plugin.name, style = RowTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val version = when {
                        plugin.tavernPages && plugins.frontendUpdated -> "已更新 · ${plugin.version}"
                        plugin.native != null -> "内置Kotlin·${plugin.version}"
                        plugin.builtIn -> "内置JS·${plugin.version}"
                        else -> plugin.version
                    }
                    Text(version, style = SectionTextStyle)
                }
                val enabled = if (plugin.tavernPages) plugins.tavernEnabled else plugin.enabled
                Box(Modifier.heightIn(min = ItemHeight)
                    .semantics { contentDescription = plugin.name }
                    .toggleable(enabled, enabled = !busy, role = Role.Switch,
                        onValueChange = { perform { plugins.enable(plugin, it) } }),
                    contentAlignment = Alignment.Center) { SwitchIndicator(enabled) }
            }
        }
    }
    val plugin = candidate ?: packages.find { it.id == selected }
    if (plugin != null) {
        val installing = candidate != null
        val previous = packages.find { it.id == plugin.id }
        val close = { candidate = null; selected = null }
        CardSheet(plugin.name, close) {
            val version = if (installing && previous != null) "${previous.version} → ${plugin.version}" else plugin.version
            Text("${plugin.id} · $version", style = SectionTextStyle)
            if (installing) {
                Text("确认后将用示例数据试运行脚本。请只安装来源可信的插件。",
                    Modifier.padding(top = RowPadding), style = RowTextStyle)
            } else if (plugin.tavernPages) {
                TavernSettings(state)
            } else {
                SwitchRow("启用插件", plugin.enabled) { perform { plugins.enable(plugin, it) } }
                if (plugin.id == ArtPluginId) {
                    ArtGroups(state, plugin, session = false)
                } else if (plugin.native is MemoryPlugin) {
                    if (plugin.enabled) SwitchRow("设为默认记忆插件", plugins.native.selection(0) == plugin.id) {
                        plugins.native.select(0, if (it) plugin.id else "")
                    }
                } else if (plugin.supportsChats) {
                    SwitchRow("默认在会话中启用", plugin.defaultEnabled) {
                        perform { plugins.setDefault(plugin, it) }
                    }
                }
                if (plugin.enabled && ViewSlot.Home in plugin.views && plugin.allows(ReadRoles)) {
                    val home = SelectedView(plugin, ViewSlot.Home)
                    SwitchRow("设为应用首页", plugins.selected() == home) {
                        plugins.select(null, if (it) home else null)
                    }
                }
            }
            if (plugin.id == "luminaweave.mvu") {
                MvuLayoutSetting(state)
                if (plugins.tavernEnabled) Text("酒馆兼容正在使用变量引擎", style = NoteTextStyle)
            }
            if (plugin.native is MarkdownBlockPlugin) {
                OpenUISettings(state, plugins.native.storage(plugin.id))
            }
            plugin.native?.Settings(plugins.native.storage(plugin.id))
            plugins.activationErrors[plugin.id]?.let { Text(it, style = NoteTextStyle) }
            if (plugin.declarations.isNotEmpty()) {
                Text("能力声明", Modifier.padding(top = RowPadding), style = SubheadingStyle)
            }
            for ((ability, purpose) in plugin.declarations) {
                val name = PluginPermissions[ability]
                val added = installing && previous != null && ability !in previous.declarations
                val label = name ?: "$ability · 暂不支持"
                Text(if (added) "新增 · $label" else label, Modifier.padding(top = RowPadding), style = RowTextStyle)
                Text(purpose, style = SectionTextStyle)
            }
            if (installing) {
                PrimaryButton({ close(); perform { plugins.install(plugin) } }, Modifier.fillMaxWidth().padding(top = GroupSpacing)) {
                    Text(if (previous == null) "安装" else "更新")
                }
                TextButton(close, Modifier.fillMaxWidth()) { Text("取消") }
            } else if (plugin.tavernPages && plugins.frontendUpdated) {
                TextButton({ close(); perform { plugins.restoreFrontend() } }) { Text("恢复内置版") }
            } else if (!plugin.builtIn) {
                TextButton({ close(); perform { plugins.uninstall(plugin) } }) { Text("卸载") }
            }
        }
    }
    error?.let {
        val close = { error = null }
        PanelDialog(onDismissRequest = close, title = { Text("插件操作失败") },
            text = { Text(it) }, confirmButton = { TextButton(close) { Text("知道了") } })
    }
}

@Composable
internal fun OpenUISettings(state: AppState, storage: PluginStorage) {
    val level = storage.openUILevel
    Text("卡片生成", Modifier.padding(top = RowPadding), style = SubheadingStyle)
    SegmentedTabs(level.ordinal, OpenUILevel.entries.size.toFloat()) {
        for (option in OpenUILevel.entries) {
            SegmentTab(option.label, option == level) { storage.openUILevel = option }
        }
    }
    val hint = when (level) {
        OpenUILevel.Off -> "只渲染回复中已有的卡片。"
        OpenUILevel.Auto -> "可视化或交互能明显改善体验时使用。"
        OpenUILevel.Prefer -> "优先使用卡片，也可用线索、物品和选择推进剧情。"
        OpenUILevel.Always -> "每轮都要求生成卡片，直接加入完整提示词。"
    }
    Text(hint, style = NoteTextStyle)
    if (level.question != null) IndependentModel(state, storage, "judge", "判断模型",
        "每轮会向判断模型发送当前输入、近期对话和场景摘要，可能产生额外费用")
}
