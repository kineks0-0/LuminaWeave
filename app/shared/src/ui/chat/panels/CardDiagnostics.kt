package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.plugin.TavernSend
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.ui.components.SheetDetail
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.settings.TavernSettings
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*

private val unsupportedExtension = Regex("""\b(?:(?:uninstall|reinstall|install|update)Extension|(?:get|upload|delete)TavernFile)\s*\(""")

internal fun AppState.cardLimitations(webSupported: Boolean): List<String> = buildList {
    val chat = current
    if (!chat.tavernEnabled) {
        add("酒馆兼容已关闭，网页和酒馆助手脚本不会加载。")
        return@buildList
    }
    val session = tavern.session
    val frontend = session?.frontend
    if (frontend == null) {
        add("酒馆适配包尚未加载。")
        return@buildList
    }
    if (!session.bridge) add("当前适配包仅支持网页显示，无法访问对话或运行酒馆助手脚本。")
    if (!webSupported) {
        add("当前平台不支持显示酒馆网页。")
    } else if (session.bridge) {
        if (WebDependency.Helper !in webPreferences.dependencies) {
            add("网页依赖中的「酒馆助手注入」已关闭，网页无法与对话交互。")
        }
        if (!plugins.tavernHelper) add("已限制酒馆网页访问对话。网页仍可显示，但无法读取或发送消息。")
        if (!frontend.allows(TavernSend)) add("当前适配包不允许网页发送消息。")
    }
    if (chat.role.tavernScripts.isNotEmpty() && !plugins.cardPermission(chat.role.id)) {
        add("该角色卡尚未启用酒馆助手脚本。")
    }
    if (chat.presetHelper.scripts.isNotEmpty() && !plugins.presetPermission(chat.preset.id)) {
        add("当前预设尚未启用酒馆助手脚本。")
    }
    val disabled = (chat.presetHelper.scripts + chat.role.tavernScripts).filterNot { plugins.scriptEnabled(chat, it) }
    if (disabled.isNotEmpty()) add("已停用脚本「${disabled.joinToString("」、「") { it.name }}」。")
    if (session.scripts.any { it.browser } &&
        (!webSupported || !plugins.tavernHelper || WebDependency.Helper !in webPreferences.dependencies)) {
        add("需要网页环境的酒馆助手脚本无法运行。")
    }
    if (session.scripts.any { script -> unsupportedExtension.containsMatchIn(script.code) }) {
        add("脚本依赖酒馆服务器文件或扩展管理，应用内无法执行这些操作。")
    }
    addAll(session.loadErrors)
    session.eventError?.let { add("最近一次脚本事件错误\n$it") }
    for ((page, reason) in session.webErrors) add("$page\n$reason")
    session.runtimeError?.let { add("当前会话运行出错\n$it") }
}

@Composable
internal fun CardDiagnostics(state: AppState, close: () -> Unit) {
    var settings by remember { mutableStateOf(false) }
    SheetDetail("角色卡诊断", close) {
        val limitations = state.cardLimitations(supportsWebPanels)
        for (line in limitations.ifEmpty { listOf("未发现已知的交互限制。") }) {
            Text(line, Modifier.padding(vertical = RowPadding), style = RowTextStyle)
        }
        SettingsLink("酒馆兼容设置") { settings = true }
    }
    if (settings) SheetDetail("酒馆兼容", { settings = false }) { TavernSettings(state) }
}
