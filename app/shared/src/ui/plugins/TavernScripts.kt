package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.layout
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.TavernScript
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

// DOM 脚本运行在各自的子窗口，悬浮控件挂到共同的父文档。
private fun scriptDocument(scripts: List<TavernScript>): String = buildString {
    append("""<div id="chat"></div><script>
        function runCardScript(id, name, code) {
            const frame = document.createElement("iframe");
            frame.hidden = true;
            document.body.appendChild(frame);
            const w = frame.contentWindow;
            const api = window.__lwUpdate.scriptApi(id, name);
            Object.assign(w, api, {TavernHelper:api});
            for (const key of ['Mvu','SillyTavern','jQuery','$','_','jsyaml','YAML','jsonpatch','toastr','z','Zod']) {
                if (key in window) w[key] = window[key];
            }
            const script = w.document.createElement("script");
            script.type = "module";
            script.textContent = code;
            w.document.body.appendChild(script);
        }
    """)
    for (script in scripts) {
        fun encoded(value: String) = JsonPrimitive(value).toString().replace("<", "\\u003c")
        append("runCardScript(${encoded(script.id)},${encoded(script.name)},${encoded(script.code)});\n")
    }
    append("</script>")
}

@Composable
internal fun TavernScripts(state: AppState, enteringChat: Boolean) {
    if (!supportsWebPanels || WebDependency.Helper !in state.webPreferences.dependencies) return
    val session = state.tavern.session ?: return
    if (!session.active() || session.loading) return
    val scripts = session.scripts.filter { it.browser }
    if (scripts.isEmpty()) return
    val source = "角色脚本 · 会话 ${session.chat.id}"
    key(session, state.restrictTavernNetwork) {
        var document by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            document = withContext(Dispatchers.Default) { scriptDocument(scripts) }
        }
        var helper by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            try {
                helper = state.plugins.tavernEngine?.tavernPages("<div></div>", source)?.firstOrNull()?.helper
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write(source, "脚本入口加载失败", "ERROR")
            }
        }
        val script = helper
        val snapshot = session.snapshot
        val visible = session.scriptsVisible
        val close = { session.scriptsVisible = false }
        NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = visible) { close() }
        // 悬浮控件通常只在启动时计算位置，隐藏面板也要按实际视口测量。
        val hidden = if (visible) Modifier else Modifier.alpha(0f).clipToBounds().clearAndSetSemantics {}.layout { measurable, constraints ->
            val panel = measurable.measure(constraints)
            layout(1, 1) { panel.place(0, 0) }
        }
        Column(hidden.fillMaxSize().background(PageSurface).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = PageInset), verticalAlignment = Alignment.CenterVertically) {
                Text("角色卡脚本", Modifier.weight(1f), style = RowTextStyle)
                TextButton(close) { Text("关闭") }
            }
            val html = document
            // 只延后新脚本的首次挂载，切回同一会话时保留运行中的网页。
            var mounted by remember { mutableStateOf(false) }
            if (script != null && snapshot != null && html != null && (mounted || !enteringChat)) {
                SideEffect { mounted = true }
                val scope = rememberCoroutineScope()
                val bridge = WebBridge("(data, post) => ($script)(data, null, post)", snapshot, background = true) { action ->
                    scope.launch {
                        try {
                            if (session.apply(null, action)) close()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            PluginLog.write(source, "脚本写入失败", "ERROR")
                        }
                    }
                }
                WebPanel(html, true, source, null, tavern = TavernWebSettings(null, state.restrictTavernNetwork, session, state.webPreferences.dependencies),
                    bridge = bridge, fallback = { Text("脚本加载失败", style = NoteTextStyle) })
            }
        }
    }
}
