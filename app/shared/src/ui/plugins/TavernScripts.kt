package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPages
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.web.localImports
import io.github.kineks0_0.luminaweave.domain.plugin.web.tavernModuleSource
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernLibraryOrigin
import io.github.kineks0_0.luminaweave.ui.plugins.panel.ScriptAnchor
import io.github.kineks0_0.luminaweave.ui.plugins.panel.TavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.panel.TavernPanelCard
import io.github.kineks0_0.luminaweave.ui.plugins.web.TavernWebSettings
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebBridge
import io.github.kineks0_0.luminaweave.ui.plugins.web.WebPanel
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

// DOM 脚本运行在各自的子窗口，悬浮控件挂到共同的父文档。
private fun scriptDocument(scripts: List<TavernScript>, dependencies: Set<WebDependency>, messages: Boolean): String = buildString {
    append(if (messages) """<div id="chat" data-messages></div>""" else """<div id="chat"></div>""")
    append("""<script>
        window.__lwUpdate.syncDisplay?.();
        // 固定定位的按钮不参与文档流，按可见元素的包围盒裁剪宿主窗口。
        (() => {
            let pending = false, last;
            const report = console.debug.bind(console);
            function measure() {
                pending = false;
                let left = innerWidth, top = innerHeight, right = 0, bottom = 0;
                function visit(el) {
                    const style = getComputedStyle(el);
                    if (style.display === 'none' || style.opacity === '0') return;
                    const r = el.getBoundingClientRect();
                    if (r.width && r.height && style.visibility === 'visible' &&
                        (el.childElementCount === 0 || style.backgroundColor !== 'rgba(0, 0, 0, 0)' ||
                         style.backgroundImage !== 'none' || style.borderStyle !== 'none' ||
                         Array.from(el.childNodes).some(n => n.nodeType === 3 && n.textContent.trim()))) {
                        left = Math.min(left, r.left); top = Math.min(top, r.top);
                        right = Math.max(right, r.right); bottom = Math.max(bottom, r.bottom);
                    }
                    for (const child of el.children) visit(child);
                }
                for (const el of document.body.children) visit(el);
                const rect = right > left && bottom > top
                    ? [left-2,top-2,right+2,bottom+2].map(v => Math.round(v * devicePixelRatio)).join(',')
                    : '0,0,0,0';
                if (last !== rect) report('lumina:bounds:' + (last = rect));
            }
            function schedule() {
                if (!pending) { pending = true; requestAnimationFrame(measure); }
            }
            const resize = window.ResizeObserver ? new ResizeObserver(schedule) : null;
            new MutationObserver(records => {
                if (resize) for (const record of records) {
                    for (const el of record.removedNodes) if (el.nodeType === 1) resize.unobserve(el);
                    for (const el of record.addedNodes) if (el.nodeType === 1) resize.observe(el);
                }
                schedule();
            }).observe(document.body, {subtree:true, childList:true, attributes:true, characterData:true});
            for (const event of ['resize','transitionend','animationend','load']) addEventListener(event, schedule, true);
            schedule();
        })();

        window.__lwCardModules = [];
        function runCardScript(id, name, code) {
            const frame = document.createElement("iframe");
            frame.name = frame.id = 'TH-script--' + name + '--' + id;
            frame.hidden = true;
            document.body.appendChild(frame);
            const w = frame.contentWindow;
            const api = window.__lwUpdate.scriptApi(id, name);
            // 部分卡片先拼接 CDN 地址再动态导入，离线时直接使用本地助手模块。
            const fetchOriginal = w.fetch.bind(w);
            w.fetch = (url, options) => {
                const path = String(url).split(/[?#]/)[0];
                if (path.endsWith('/mvu_zod.js') || /\/MagVarUpdate[@/]/i.test(path)) {
                    const source = path.endsWith('/mvu_zod.js')
                        ? ${JsonPrimitive(tavernModuleSource("mvu_zod"))}
                        : ${JsonPrimitive(tavernModuleSource("mvu"))};
                    return Promise.resolve(new w.Response(source, {headers:{'Content-Type':'application/javascript'}}));
                }
                return fetchOriginal(url, options);
            };
            w.__lwImport = url => {
                const path = String(url).split(/[?#]/)[0];
                if (path.endsWith('/mvu_zod.js')) url = '${TavernLibraryOrigin}esm/mvu_zod';
                if (/\/MagVarUpdate[@/]/i.test(path)) url = '${TavernLibraryOrigin}esm/mvu';
                return import(url);
            };
            const wait = api.waitGlobalInitialized;
            api.waitGlobalInitialized = async key => {
                const value = await wait(key);
                Object.defineProperty(w, key, {configurable:true, get:() => window[key]});
                return value;
            };
            Object.assign(w, api, {TavernHelper:api});
            w.addEventListener('error', e => console.error('lumina:event-error:' + name + ' · ' + e.message));
            w.addEventListener('unhandledrejection', e => console.error('lumina:event-error:' + name + ' · ' + e.reason));
            if (api.getScriptButtons && api.getScriptButtons().length) api.replaceScriptButtons(api.getScriptButtons());
            for (const key of ['Mvu','SillyTavern','Vue','VueRouter','jQuery','$','_','jsyaml','YAML','JSON5','JSONRepair','registerMvuSchema','jsonpatch','toastr','z','Zod']) {
                if (key in window && !(key in api)) w[key] = window[key];
            }
            const script = w.document.createElement("script");
            script.type = "module";
            window.__lwCardModules.push(new Promise(resolve => {
                script.onload = resolve;
                script.onerror = () => {
                    console.error('lumina:event-error:' + name + ' · 模块加载失败，请检查依赖和联网设置');
                    resolve();
                };
            }));
            script.textContent = code;
            w.document.body.appendChild(script);
        }
    """)
    for (script in scripts) {
        fun encoded(value: String) = JsonPrimitive(value).toString().replace("<", "\\u003c")
        val local = script.code.localImports(dependencies)
        val code = if ("MagVarUpdate" in local || "mvu_zod" in local)
            local.replace(Regex("""\bimport\s*\(\s*([A-Za-z_$][\w$]*)\s*\)"""), "window.__lwImport($1)") else local
        append("runCardScript(${encoded(script.id)},${encoded(script.name)},${encoded(code)});\n")
    }
    append("</script>")
}

@Composable
internal fun TavernScripts(state: AppState, panel: TavernPanel, chatSettled: Boolean, show: Boolean) {
    val session = panel.session
    val full = show && session.panelFullscreen
    val close = { session.panelFullscreen = false }
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = full) { close() }
    if (full) TavernPanelCard(panel, Modifier.fillMaxSize().background(PageSurface).safeDrawingPadding(), full = true)
    if (!panel.scripts || session.loading) return
    val scripts = remember(session) { session.scripts.filter { it.browser } }
    val window = LocalWindowInfo.current.containerSize
    val viewport = with(LocalDensity.current) {
        IntSize((minOf(window.width.toDp(), ContentMaxWidth) - TranscriptInset * 2).roundToPx().coerceAtLeast(1),
            minOf(window.height / 3, 360.dp.roundToPx()).coerceAtLeast(1))
    }
    val source = "角色脚本 · 会话 ${session.chat.id}"
    val dependencies = state.webPreferences.dependencies
    key(session, state.restrictTavernNetwork, dependencies) {
        var document by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            document = withContext(Dispatchers.Default) { scriptDocument(scripts, dependencies, session.mirrorMessages) }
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
        val anchor = panel.anchor?.takeIf { show && !it.visible.isEmpty && it.full == full &&
            (full || (panel.bounds?.isEmpty == false && !panel.collapsed && !panel.showingVariables)) }
        Box(scriptPosition(anchor, viewport, panel.bounds)) {
            val html = document
            // 只延后新脚本的首次挂载，切回同一会话时保留运行中的网页。
            var mounted by remember { mutableStateOf(false) }
            if (script != null && snapshot != null && html != null && (mounted || chatSettled)) {
                SideEffect { mounted = true }
                val scope = rememberCoroutineScope()
                val binding = remember(script) { "(data, post) => ($script)(data, null, post)" }
                val bridge = WebBridge(binding, snapshot, background = true,
                    onBounds = { if (!session.panelFullscreen) panel.bounds = it }) { action ->
                    scope.launch {
                        try {
                            if (session.apply(null, action) && session.panelFullscreen) close()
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

// 保持网页视口稳定，只移动裁剪窗口，避免百分比布局随宿主反复缩放。
private fun scriptPosition(anchor: ScriptAnchor?, viewport: IntSize, bounds: IntRect?): Modifier {
    if (anchor == null) return Modifier.alpha(0f).clipToBounds().clearAndSetSemantics {}.layout { measurable, _ ->
        val page = measurable.measure(Constraints.fixed(viewport.width, viewport.height))
        layout(1, 1) { page.place(0, 0) }
    }
    val slot = anchor.bounds.roundToIntRect()
    val clip = anchor.visible.roundToIntRect()
    val size = if (anchor.full) slot.size else viewport
    val origin = if (anchor.full || bounds == null || bounds.isEmpty) IntOffset.Zero else bounds.topLeft
    return Modifier.absoluteOffset { clip.topLeft }.clipToBounds().layout { measurable, _ ->
        val page = measurable.measure(Constraints.fixed(size.width, size.height))
        layout(clip.width, clip.height) { page.place(slot.topLeft - clip.topLeft - origin) }
    }
}
