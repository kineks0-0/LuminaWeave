package io.github.kineks0_0.luminaweave.ui.plugins

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import kotlinx.coroutines.asExecutor
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.sdk.RenderCachePolicy
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import io.github.kineks0_0.luminaweave.ui.chat.components.staticPanel
import io.github.kineks0_0.luminaweave.app.plugins.TavernSession
import io.github.kineks0_0.luminaweave.app.plugins.TavernSnapshot
import io.github.kineks0_0.luminaweave.app.plugins.TavernRequests
import io.github.kineks0_0.luminaweave.app.plugins.prepareTavernMessages
import io.github.kineks0_0.luminaweave.app.plugins.lodashLibrary
import io.github.kineks0_0.luminaweave.app.plugins.yamlLibrary
import io.github.kineks0_0.luminaweave.app.plugins.patchLibrary
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.TavernVueUrl
import io.github.kineks0_0.luminaweave.domain.plugin.localTavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernLibraryOrigin as LibraryOrigin
import io.github.kineks0_0.luminaweave.domain.plugin.tavernModuleSource
import io.github.kineks0_0.luminaweave.domain.plugin.moduleDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebPerformance
import io.github.kineks0_0.luminaweave.app.plugins.webLibrary
import io.github.kineks0_0.luminaweave.app.plugins.zodWebLibrary
import io.github.kineks0_0.luminaweave.domain.plugin.parseViewAction
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import io.github.kineks0_0.luminaweave.ui.theme.LocalDarkTheme
import io.github.kineks0_0.luminaweave.ui.chat.LocalChatSettled
import io.github.kineks0_0.luminaweave.ui.chat.LocalChatVisible
import io.github.kineks0_0.luminaweave.ui.chat.components.ChatHint
import io.github.kineks0_0.luminaweave.ui.theme.ChatStyles
import io.github.kineks0_0.luminaweave.ui.theme.wrapReply
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference

internal actual val supportsWebPanels = true

// 预热、角色脚本和消息网页共用一次初始化。失败时沿用创建网页时的回退逻辑。
private var webStartup: CompletableDeferred<Unit>? = null

private suspend fun awaitWebStartup(context: Context) {
    val startup = webStartup ?: CompletableDeferred<Unit>().also { done ->
        webStartup = done
        val executor = Dispatchers.IO.asExecutor()
        val config = WebViewStartUpConfig.Builder { task ->
            executor.execute { runCatching { task.run() }.onFailure { done.complete(Unit) } }
        }.build()
        WebViewCompat.startUpWebView(context.applicationContext, config,
            object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
                override fun onResult(result: WebViewStartUpResult) { done.complete(Unit) }
                override fun onError(error: WebViewStartupException) { done.complete(Unit) }
            })
    }
    startup.await()
}

private class InlineWebView(context: Context, val minHeightPx: Int) : WebView(context) {
    val stats = PageStats(this)
    private var lastY = 0f

    // WebView 的 WRAP_CONTENT 可能只把下限留给外层容器，网页自身也需要同样的视口。
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val start = if (WebStats.sampling) System.nanoTime() else 0L
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (measuredHeight < minHeightPx) setMeasuredDimension(measuredWidth, minHeightPx)
        if (start != 0L) {
            stats.measures++
            WebStats.measurements++
            stats.measureNanos += System.nanoTime() - start
        }
    }

    // 网页还能向滑动方向滚动时优先处理手势，到达边界后交还给聊天列表。
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = super.onTouchEvent(event)
        val scroll = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> canScrollVertically(1) || canScrollVertically(-1)
            MotionEvent.ACTION_MOVE -> canScrollVertically(if (event.y < lastY) 1 else -1)
            else -> false
        }
        parent?.requestDisallowInterceptTouchEvent(scroll)
        lastY = event.y
        return handled
    }
}

private class WebPage(val web: WebView, val html: String, val scripts: Boolean, val dark: Boolean, val script: String?) {
    val stats = (web as? InlineWebView)?.stats ?: PageStats(web)
    @Volatile var retired = false
    var discard = false
    var shown = false
    var frame: Pair<PageKey, TavernSession>? = null
    private var previewCapture: Job? = null
    private var previewDirty = false
    private var resizing = false
    private val settled = Runnable {
        resizing = false
        refreshPreview()
    }
    // 只观察网页自身的高度，列表滚动和外层展开动画不重置计时。
    private val resize = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom > top && oldBottom > oldTop && bottom - top != oldBottom - oldTop) {
            previewDirty = true
            resizing = true
            web.removeCallbacks(settled)
            web.postDelayed(settled, 1000L)
        }
    }
    var action: ((String) -> Unit)? = null
    var requests: TavernRequests? = null
    var prepareId = 0
    val pendingPrompts = mutableMapOf<Int, CompletableDeferred<JsonArray>>()
    // 离屏网页只需识别是否已同步，完整快照由当前会话持有。
    var delivered: WeakReference<TavernSnapshot>? = null
    val initialScript = AtomicReference<InputStream?>()
    var waitingForPanel = false
    var savedPanel: Pair<String, String>? = null
    var displayedHtml: String? = null
    private var originalPanel: String? = null
    var displayStyle = ""
    val loaded = mutableStateOf(false)
    val visualReady = mutableStateOf(false)
    val failed = mutableStateOf(false)

    fun updatePanel(updated: String?, css: String, original: String?) {
        if (displayStyle == css && displayedHtml == updated && originalPanel == original) return
        previewDirty = true
        if (displayStyle != css) {
            displayStyle = css
            web.evaluateJavascript("window.__lwUpdate?.styleDisplay?.(${JsonPrimitive(css)})", null)
        }
        if (displayedHtml != updated || originalPanel != original) {
            originalPanel = original
            displayedHtml = updated
            web.evaluateJavascript("window.__lwUpdate?.patchDisplay?.(${JsonPrimitive(updated ?: html)}, ${JsonPrimitive(original)})", null)
        }
    }

    fun visibility(visible: Boolean, running: Boolean) {
        val status = if (visible) "可见" else if (running) "离屏运行" else "离屏暂停"
        if (stats.status == status) return
        if (running) web.onResume()
        if (scripts && !failed.value) web.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('lumina:visibility',{detail:{visible:$visible,running:$running}}))", null)
        if (!running) web.onPause()
        stats.status = status
    }

    fun bindFrame(key: PageKey, session: TavernSession) {
        if (frame != null) return
        frame = key to session
        web.addOnLayoutChangeListener(resize)
        previewDirty = true
        // 等首屏按网页实际高度完成布局，再读取尺寸。
        web.postOnAnimation { refreshPreview() }
    }

    fun refreshPreview() {
        val (key, session) = frame ?: return
        if (!previewDirty || resizing || retired || failed.value) return
        previewDirty = false
        previewCapture = captureFrame(web, key, html, session, stats)
    }

    fun release(done: () -> Unit = { web.disposePage() }) {
        retired = true
        web.removeOnLayoutChangeListener(resize)
        web.removeCallbacks(settled)
        previewCapture?.cancel()
        stats.reload = null
        stats.release = null
        val target = frame
        if (target == null || failed.value || !visualReady.value) return done()
        stats.status = "回收中"
        web.onPause()
        captureFrame(web, target.first, html, target.second, stats, done) ?: done()
    }
}

private fun WebView.disposePage() {
    WebStats.remove(this)
    destroy()
}

private class WebPanelCache(val options: WebPerformance, private val latestLimit: Int?) {
    private val warm = mutableListOf<InlineWebView>()
    private var spare: InlineWebView? = null

    private val idle = linkedMapOf<PageKey, WebPage>()
    private var closed = false
    private val revisions = mutableMapOf<Int, Int>()
    private var latest: Int? = null
    val loads = Semaphore(options.maxLoads.takeIf { it > 0 } ?: Int.MAX_VALUE)

    private fun obsolete(id: PageKey) = id.revision < (revisions[id.reply.message] ?: 0)

    fun invalidate(message: Int, revision: Int) {
        revisions[message] = revision
        for (id in idle.keys.filter(::obsolete)) {
            idle.remove(id)!!.apply { frame = null; release() }
        }
        updateRunning()
    }

    private var lastPageFrame = -1L

    suspend fun awaitPageFrame() {
        if (!options.stagger) return
        var frame = withFrameNanos { it }
        while (frame == lastPageFrame) frame = withFrameNanos { it }
        lastPageFrame = frame
    }

    suspend fun prewarm(context: Context, minimum: Int) {
        if (options.warm > 0) awaitWebStartup(context)
        repeat((options.warm - warm.size).coerceAtLeast(0)) {
            withFrameNanos { }
            awaitPageFrame()
            val view = runCatching { InlineWebView(context, minimum) }.getOrNull() ?: return
            warm.add(view)
            view.stats.status = "预热"
            view.stats.release = { if (warm.remove(view)) view.disposePage() }
            WebStats.add(view.stats)
        }
    }

    fun acquire(): InlineWebView? {
        val view = spare?.takeIf { it.stats.status == "可复用" }
        if (view != null) {
            spare = null
            view.onResume()
            view.stats.reuses++
            WebStats.reused++
            return view
        }
        return warm.removeFirstOrNull()
    }

    // 只在当前会话池内复用。空白文档加载完成前，旧实例不能绑定到新消息。
    private fun retire(page: WebPage) = page.release {
        val view = page.web as InlineWebView
        if (closed || !options.reuse || spare != null || page.failed.value) {
            view.disposePage()
            return@release
        }
        spare = view
        view.stats.status = "重置中"
        view.stats.source = ""
        view.stats.release = {
            if (spare === view) {
                spare = null
                view.disposePage()
            }
        }
        view.stopLoading()
        view.webChromeClient = null
        view.clearFormData()
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(web: WebView, url: String) {
                if (spare !== view || url != "https://reset.lumina.invalid/") return
                web.clearHistory()
                web.onPause()
                view.stats.status = "可复用"
            }
            override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (spare === view) view.stats.release?.invoke()
                return true
            }
        }
        view.onResume()
        view.evaluateJavascript("window.name=''; sessionStorage.clear()", null)
        view.loadDataWithBaseURL("https://reset.lumina.invalid/", "<!doctype html><title></title>", "text/html", "UTF-8", null)
    }

    fun contains(id: PageKey) = id in idle

    private fun updateRunning() {
        idle.values.reversed().forEachIndexed { index, page ->
            page.visibility(false, index < options.running)
        }
    }

    fun take(id: PageKey, html: String, scripts: Boolean, dark: Boolean, script: String?): WebPage? {
        val page = idle.remove(id) ?: return null
        updateRunning()
        if (!page.failed.value && page.html == html && page.script == script && page.scripts == scripts && (scripts || page.dark == dark)) {
            return page
        }
        page.frame = null
        page.release()
        return null
    }

    fun keepLatest(message: Int?) {
        if (latest == message) return
        latest = message
        trim()
    }

    private fun trim() {
        if (idle.size > options.keep) {
            val ordinary = idle.keys.filterNot { id ->
                id.keepLatest(latest, latestLimit) && idle[id]?.shown == true
            }
            for (id in ordinary.dropLast(options.keep)) retire(idle.remove(id)!!)
        }
        updateRunning()
    }

    fun recycle(id: PageKey, page: WebPage) {
        val web = page.web
        (web.parent as? ViewGroup)?.removeView(web)
        page.stats.reload = null
        if (obsolete(id)) {
            page.frame = null
            page.release()
            return
        }
        if (closed || page.discard || page.failed.value || !page.visualReady.value) {
            page.release()
            return
        }
        idle.remove(id)?.apply { frame = null; release() }
        idle[id] = page
        page.stats.release = {
            if (idle.remove(id) != null) {
                page.release()
                updateRunning()
            }
        }
        trim()
    }

    fun close() {
        closed = true
        idle.values.toList().asReversed().forEach { it.release() }
        idle.clear()
        warm.forEach { it.disposePage() }
        warm.clear()
        spare?.disposePage()
        spare = null
    }
}

private val LocalCache = staticCompositionLocalOf<WebPanelCache?> { null }

@Composable
internal actual fun WebPanelScope(settings: TavernWebSettings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val minimum = with(LocalDensity.current) { (settings.height?.first ?: 0).dp.roundToPx() }
    val cache = remember(context, settings, minimum) {
        if (settings.height != null) WebPanelCache(settings.performance, settings.keepLatestLimit) else null
    }
    if (settings.keepLatestLimit != null && cache != null) LaunchedEffect(cache) {
        snapshotFlow { settings.session?.chat?.messages?.lastOrNull()?.id }.collect { cache.keepLatest(it) }
    }
    DisposableEffect(cache) {
        val unsubscribe = cache?.let { settings.session?.observeEdits(it::invalidate) }
        onDispose {
            unsubscribe?.invoke()
            cache?.close()
        }
    }
    CompositionLocalProvider(LocalTavernWeb provides settings, LocalCache provides cache, content = content)
    // 预热随转场启停，放在消息内容之后，避免影响已挂载的网页。
    if (!settings.performance.prewarm || !LocalChatSettled.current) return
    val chat = settings.session?.chat
    val preparingPages = cache != null && chat != null && chat.generatingBranch == chat.active &&
        chat.scripts.any { it.applies(Target.Reply, 0, display = true) && it.hasWebTemplate }
    if (settings.hasPages || LocalTavernPanel.current?.scripts == true || preparingPages) {
        LaunchedEffect(cache, settings) {
            if (webStartup == null) {
                withFrameNanos { }
                awaitWebStartup(context)
            }
            cache?.prewarm(context, minimum)
        }
    }
}

// 每个库独立延迟读取。关闭的库既不写入文档，也不响应网页的资源请求。
private val libraries = mapOf(
    WebDependency.JQuery to lazy { webLibrary("jquery/3.8.0/jquery.min.js").encodeToByteArray() },
    WebDependency.Lodash to lazy { lodashLibrary.encodeToByteArray() },
    WebDependency.Yaml to lazy { yamlLibrary.encodeToByteArray() },
    WebDependency.Patch to lazy { patchLibrary.encodeToByteArray() },
    WebDependency.Zod to lazy { zodWebLibrary.encodeToByteArray() },
    WebDependency.Vue to lazy {
        requireNotNull(WebPanelCache::class.java.getResourceAsStream("/tavern/vue.esm-browser.prod.js")).use { it.readBytes() }
    },
    WebDependency.Tailwind to lazy {
        requireNotNull(WebPanelCache::class.java.getResourceAsStream("/tavern/tailwindcss.min.js")).use { it.readBytes() }
    }
)
private val WebDependency.url get() = "$LibraryOrigin$name.js"
private const val SnapshotUrl = "${LibraryOrigin}snapshot.js"

private fun scriptTag(url: String) = """<script src="$url"></script>"""

private fun offlinePolicy(scripts: Boolean, vue: Boolean): String {
    // Vue 的浏览器构建使用 Function 编译模板，只在加载该模块的文档开启。
    val compiler = if (vue) " 'unsafe-eval'" else ""
    return """<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src ${if (scripts) "'unsafe-inline' $LibraryOrigin$compiler" else "'none'"}; style-src 'unsafe-inline'; img-src data:; font-src data:; form-action 'none'; base-uri 'none'">"""
}

private fun header(scripts: Boolean, dark: Boolean, allowNetwork: Boolean, vue: Boolean) = """<!doctype html><html><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
${if (allowNetwork) "" else offlinePolicy(scripts, vue)}
<link rel="icon" href="data:,">
<style>html,body{margin:0;min-height:100%;font-family:sans-serif}
html{color:var(--lw-text,${if (dark) "#ffffff" else "#101010"});color-scheme:var(--lw-scheme,${if (dark) "dark" else "light"})}</style>"""

// 快照包含未经处理的消息正文，不能让其中的 </script> 提前结束引导脚本。
private fun String.asScriptLiteral() = JsonPrimitive(this).toString().replace("<", "\\u003c")
private fun String.asScriptData() = "JSON.parse(" + asScriptLiteral() + ")"

// 只影响当前文档，不调用会暂停全部 WebView 的 pauseTimers。
private const val OffscreenThrottle = """<script>
(() => {
    const interval = window.setInterval.bind(window);
    let paused = false, animations = [];
    window.setInterval = (fn, ms, ...args) => {
        if (typeof fn !== 'function') return interval(fn, ms, ...args);
        return interval(function(...values) {
            if (!paused) fn.apply(this, values);
        }, ms, ...args);
    };
    window.addEventListener('lumina:visibility', ({detail}) => {
        if (paused === !detail.running) return;
        paused = !detail.running;
        if (paused) {
            animations = document.getAnimations ? document.getAnimations().filter(a => a.playState === 'running') : [];
            animations.forEach(a => a.pause());
        } else {
            animations.filter(a => a.playState === 'paused').forEach(a => a.play());
            animations = [];
        }
    });
})();
</script>"""

private fun WebPage.document(
    allowNetwork: Boolean, dependencies: Set<WebDependency>, bridge: WebBridge?, throttle: Boolean, css: String, panel: String?
): String {
    val source = if (bridge?.background == true) html else html.localTavernPage(dependencies)
    val body = when {
        // 使用与后续更新相同的 DOM 补丁，首帧不再先显示未替换的面板。
        panel != null -> """</head><body><script>window.__lwUpdate.patchDisplay(${panel.asScriptLiteral()})</script></body></html>"""
        source.startsWith("<!doctype", true) || source.startsWith("<html", true) -> source
        else -> "</head><body>$source</body></html>"
    }
    val init = if (bridge == null || script == null) "" else {
        // 每页只编码自己的绑定脚本，快照由资源请求顺序读取，不随 HTML 在主线程转码。
        val bootstrap = """window.__lwUpdate = data => {
            window.__lwUpdate = ($script)(data, action => {
                if (action.display && action.renderNode && window.__lwDisplay && Object.keys(action).length === 2) {
                    window.__lwDisplay.postMessage(JSON.stringify(action));
                    return;
                }
                location.href = action.signal
                    ? "lumina://signal?event=" + encodeURIComponent(JSON.stringify(action.signal))
                    : "lumina://tavern?action=" + encodeURIComponent(JSON.stringify(action));
            });
            ${if (css.isEmpty()) "" else "window.__lwUpdate.styleDisplay?.(${css.asScriptLiteral()});"}
        };"""
        initialScript.set(bridge.data.open(bootstrap))
        scriptTag(SnapshotUrl)
    }
    val libs = buildString {
        if (scripts && throttle) append(OffscreenThrottle)
        for (lib in libraries.keys) if (lib != WebDependency.Vue && lib in dependencies) append(scriptTag(lib.url))
    }
    val compiler = WebDependency.Vue in dependencies && TavernVueUrl in source && (bridge?.background == true || source != html)
    return header(scripts, dark, allowNetwork, compiler) + libs + init + body
}

@Composable
internal actual fun WebPanel(
    html: String, scripts: Boolean, source: String, click: ((Int) -> Unit)?,
    pageKey: PageKey?, tavern: TavernWebSettings?, bridge: WebBridge?,
    scrolling: Boolean, preloading: Boolean, paused: Boolean, onReady: (() -> Unit)?, fallback: @Composable () -> Unit
) {
    // 离开聊天时沿用列表滚出屏幕的回收策略，保留会话内的网页池。
    if (pageKey != null && !LocalChatVisible.current) {
        Spacer(Modifier.fillMaxWidth().pageSize(pageKey, ready = false))
        return
    }
    val frame = pageKey?.frame
    val session = tavern?.session
    if (frame == null || session == null || preloading) {
        LiveWebPanel(html, scripts, source, click, pageKey, tavern, bridge, scrolling, preloading, paused, fallback, onReady)
        return
    }
    val cache = LocalCache.current
    val available = remember(pageKey, cache) { cache?.contains(pageKey) == true }
    BoxWithConstraints(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
        key(scripts, bridge?.script) {
            FrameHost(pageKey, frame, html, session, tavern, available, scrolling, constraints.maxWidth) { id, content, ready, release ->
                LiveWebPanel(content, scripts, source, click, id, tavern, bridge, scrolling, false, paused, fallback, {
                    ready()
                    onReady?.invoke()
                }, release)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LiveWebPanel(
    html: String, scripts: Boolean, source: String, click: ((Int) -> Unit)?,
    pageKey: PageKey?, tavern: TavernWebSettings?, bridge: WebBridge?,
    scrolling: Boolean, preloading: Boolean, paused: Boolean, fallback: @Composable () -> Unit,
    onReady: (() -> Unit)? = null, onReleaseFrame: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val onClick by rememberUpdatedState(click)
    val cache = LocalCache.current
    val inlinePage = pageKey != null
    // 缓存页直接参与淡入，新网页等转场结束再创建。
    var mounted by remember(pageKey, html) { mutableStateOf(false) }
    if (pageKey != null && !mounted && !LocalChatSettled.current && cache?.contains(pageKey) != true) {
        Spacer(Modifier.fillMaxWidth().pageSize(pageKey, ready = false))
        return
    }
    val allowNetwork = scripts && tavern?.restrictNetwork == false
    val minHeight = LocalTavernWeb.current.height?.first ?: 0
    val minHeightPx = with(LocalDensity.current) { minHeight.dp.roundToPx() }
    val log = "网页 · $source"
    val currentScripts by rememberUpdatedState(scripts)
    val script = bridge?.script.takeIf { scripts }
    val background = bridge?.background == true
    val dependencies = when {
        !scripts || tavern == null -> emptySet()
        background -> tavern.dependencies - WebDependency.Tailwind
        else -> tavern.dependencies
    }
    var revision by remember(pageKey, html) { mutableIntStateOf(0) }
    var released by remember(pageKey, html) { mutableStateOf(false) }
    if (released) {
        val space = if (pageKey == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().pageSize(pageKey, ready = false)
        Box(space, contentAlignment = androidx.compose.ui.Alignment.Center) {
            TextButton({ released = false; revision++ }) {
                ChatHint(enabled = pageKey != null && !ChatStyles.wrapReply) { Text("重新加载网页") }
            }
        }
        return
    }
    val page = key(context, cache, dependencies, revision, pageKey, html, scripts, script, allowNetwork, !scripts && dark, minHeightPx) {
        if (preloading && pageKey != null && cache?.contains(pageKey) == true) return
        val cached = remember {
            if (pageKey == null || cache == null) null else cache.take(pageKey, html, scripts, dark, script)
        }
        val loading = if (cached == null && pageKey != null && cache != null) {
            val complete = remember { CompletableDeferred<Unit>() }
            var granted by remember { mutableStateOf(false) }
            val panel = LocalTavernPanel.current
            if (granted || !scrolling || !cache.options.defer) LaunchedEffect(Unit) {
                cache.loads.withPermit {
                    awaitWebStartup(context)
                    if (cache.options.stagger && panel?.scripts == true) panel.session.awaitScriptFrame()
                    cache.awaitPageFrame()
                    granted = true
                    complete.await()
                }
            }
            if (!granted) {
                Spacer(Modifier.fillMaxWidth().pageSize(pageKey, ready = false))
                return
            }
            complete
        } else null
        if (loading == null && cached == null) {
            var ready by remember { mutableStateOf(webStartup?.isCompleted == true) }
            if (!ready) {
                LaunchedEffect(Unit) {
                    awaitWebStartup(context)
                    ready = true
                }
                return
            }
        }
        val instance = cached ?: remember {
            runCatching {
                val start = System.nanoTime()
                val web = if (inlinePage) cache?.acquire() ?: InlineWebView(context, minHeightPx) else WebView(context)
                WebPage(web, html, scripts, dark, script).also {
                    it.stats.begin(start, source, !inlinePage, revision)
                }
            }.getOrNull()
        }
        if (loading != null && (instance == null || instance.failed.value || instance.visualReady.value)) {
            SideEffect { loading.complete(Unit) }
        }
        instance
    }
    if (page == null || page.failed.value) {
        LaunchedEffect(Unit) {
            if (background) tavern?.session?.allowInlinePages(failed = true)
            PluginLog.write(log, "网页加载失败，已回退", "ERROR")
            val address = pageKey?.frame
            if (address != null && tavern?.session?.frames?.sizes?.containsKey(address) == true) {
                onReleaseFrame?.invoke()
            }
        }
        fallback()
        return
    }
    if (preloading && page.visualReady.value) return
    val web = page.web
    val stats = page.stats
    key(web) {
        var loaded by page.loaded
        var failed by page.failed
        SideEffect {
            mounted = true
            if (!preloading) page.shown = true
            page.action = if (preloading || paused) null else bridge?.action
            if (inlinePage && !preloading) page.visibility(!paused, !paused)
            stats.release = {
                page.discard = true
                if (onReleaseFrame != null && page.visualReady.value) onReleaseFrame() else released = true
            }
            stats.reload = { page.discard = true; revision++ }
        }
        val session = tavern?.session
        val message = bridge?.message.takeIf { scripts }
        val index = pageKey?.index ?: bridge?.pageIndex ?: 0
        fun panel() = message?.let { session?.display?.panel(it, index) }
        val staticPage = message != null && remember(html) { html.staticPanel() }
        val panelReply = pageKey?.reply?.takeIf { staticPage && session?.panelNode?.cache == RenderCachePolicy.Persistent }
        val pipeline = if (staticPage && session?.mirrorMessages == true)
            session.display.pipeline.value.takeIf { it.hasIncrementalConsumers } else null
        fun panelStyle() = if (staticPage) session?.displayStyle.orEmpty() else ""
        fun reveal() {
            web.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (page.retired) return
                    stats.visualNanos = System.nanoTime() - stats.start
                    page.visualReady.value = true
                    if (background) session?.allowInlinePages()
                }
            })
        }
        if (session != null && bridge != null && scripts && !preloading && !paused) {
            val scope = rememberCoroutineScope()
            DisposableEffect(page, session) {
                val requests = TavernRequests(session, scope, bridge.message) { message ->
                    if (!page.retired) web.evaluateJavascript(
                        "window.__lwUpdate?.reply?.(${message.toString().asScriptData()})", null)
                }
                page.requests = requests
                onDispose {
                    if (requests.running) page.discard = true
                    requests.close()
                    page.requests = null
                }
            }
        }
        val staggerReveal = remember(page) {
            !page.visualReady.value && pageKey?.reply?.fromStream == true && pageKey.pageCount > 1
        }
        if (!preloading && page.visualReady.value) {
            if (pageKey?.frame != null && session != null) SideEffect { page.bindFrame(pageKey, session) }
            if (onReady != null) {
                val notifyReady by rememberUpdatedState(onReady)
                LaunchedEffect(page) {
                    // 分帧创建的网页仍可能同时就绪，展开折叠行时也要错开首次绘制。
                    if (staggerReveal) cache?.awaitPageFrame()
                    notifyReady()
                }
            }
        }
        LaunchedEffect(web) {
            if (loaded) return@LaunchedEffect
            val origin = if (session == null) "https://lumina.invalid/"
                else "https://c${session.chat.id}-${session.branch.id}.lumina.invalid/"
            // 纯显示更新走当前角色脚本主文档的消息通道，避免每次刷新都发起网页导航。
            if (background && session != null && session.mirrorMessages &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(web, "__lwDisplay", setOf(origin.removeSuffix("/"))) { _, event, _, main, _ ->
                    if (main && !page.retired && web.isAttachedToWindow) {
                        runCatching {
                            val action = Json.parseToJsonElement(requireNotNull(event.data)).jsonObject
                            if (action.getValue("renderNode").jsonPrimitive.content == session.panelNode?.id)
                                session.updateDisplay(action.getValue("display").jsonObject)
                        }.onFailure { PluginLog.write(log, "面板更新失败", "ERROR") }
                    }
                }
            }
            val profile = WebStats.developer
            if (panelReply != null && message != null && session?.canRestorePanel(message) == true) {
                page.savedPanel = panelReply.panel(index)
            }
            // 读取缓存期间可能已收到本轮脚本结果，实时结果优先。
            val saved = page.savedPanel?.takeIf { message != null && session?.canRestorePanel(message) == true }
            val css = saved?.second ?: panelStyle()
            page.displayStyle = css
            val initial = saved?.first ?: panel()
            // 先加载网页依赖，保留原有高度或快照。首次替换就绪前不把原面板写入 DOM。
            page.waitingForPanel = pipeline != null || (staticPage && initial == null && session?.waitingForPanel() == true &&
                !session.display.hasDisplay(message))
            val firstHtml = if (page.waitingForPanel) "" else initial
            page.displayedHtml = firstHtml
            val content = withContext(Dispatchers.Default) {
                val start = System.nanoTime()
                page.document(allowNetwork, dependencies, bridge, inlinePage && cache?.options?.throttle == true, css, firstHtml).also {
                    stats.buildNanos = System.nanoTime() - start
                    if (profile) stats.documentBytes = it.encodeToByteArray().size
                }
            }
            stats.helper = script != null
            if (inlinePage && !preloading) WebStats.fresh++
            page.delivered = bridge?.data?.let(::WeakReference)
            if (scripts) session?.webErrors?.remove(source)
            val start = System.nanoTime()
            web.loadDataWithBaseURL(origin, content, "text/html", "UTF-8", null)
            stats.submitNanos = System.nanoTime() - start
        }
        if (loaded && background && scripts && session?.waitForBrowserHook == true) DisposableEffect(page, session) {
            session.browserRequest = { data ->
                val result = CompletableDeferred<JsonArray>()
                val id = ++page.prepareId
                page.pendingPrompts[id] = result
                web.evaluateJavascript("""(async () => {
                    const request = ${data.toString().asScriptData()};
                    try {
                        const messages = await ($prepareTavernMessages)(request, window.__lwUpdate.emit);
                        location.href = "lumina://prepared?id=$id&messages=" + encodeURIComponent(messages);
                    } catch (_) { location.href = "lumina://prepared?id=$id"; }
                })()""", null)
                try { result.await() }
                finally { page.pendingPrompts.remove(id) }
            }
            onDispose {
                session.browserRequest = null
                page.pendingPrompts.values.toList().forEach { it.completeExceptionally(IllegalStateException("脚本已卸载")) }
            }
        }
        if (!paused && loaded && bridge != null && scripts && session != null) LaunchedEffect(page, session) {
            val events = if (background) session.branch.scriptEvents else session.branch.tavernEvents
            events.collect { event ->
                if (!background && event.firstOrNull() == JsonPrimitive("__lwDisplayClick")) return@collect
                web.evaluateJavascript("window.__lwUpdate && window.__lwUpdate.emit && window.__lwUpdate.emit(...${event.toString().asScriptData()})", null)
            }
        }
        if (!paused && loaded && session != null && message != null) {
            LaunchedEffect(page, session, message, index, pipeline) {
                if (page.waitingForPanel && page.savedPanel == null && !session.display.hasDisplay(message)) {
                    session.awaitInitialPanel(message, index)
                }
                // 命中缓存时不受首屏超时影响，等待真实替换或明确撤销。
                var pending = page.savedPanel
                fun flush() {
                    if (pending != page.savedPanel) {
                        panelReply?.savePanel(index, pending)
                        page.savedPanel = pending
                    }
                }
                try {
                    snapshotFlow {
                        page.savedPanel?.takeIf { session.canRestorePanel(message) } ?: (panel() to panelStyle())
                    }.collectLatest { (updated, css) ->
                        val input = updated ?: html
                        val processed = pipeline?.render(RenderPoint.AfterParse, input, session.chat.id,
                            session.branch.id, message, session.display.cache, index, incremental = true)
                        val passive = processed != null && processed != input
                        page.updatePanel(if (passive) processed else updated, css, input.takeIf { passive })
                        if (page.waitingForPanel) {
                            page.waitingForPanel = false
                            reveal()
                        }
                        if (panelReply == null || !session.scriptsAuthorized || !session.display.hasDisplay(message)) return@collectLatest
                        pending = updated?.let { it to css }
                        if (pending != page.savedPanel) {
                            delay(350)
                            flush()
                            page.refreshPreview()
                        }
                    }
                } finally {
                    flush()
                }
            }
        }
        if (loaded && bridge != null && scripts && !paused) LaunchedEffect(bridge.data) {
            if (page.delivered?.get() !== bridge.data) {
                val update = withContext(Dispatchers.Default) { bridge.data.update }
                page.delivered = WeakReference(bridge.data)
                web.evaluateJavascript(update, null)
            }
        }
        // 只更新继承的默认颜色，保留插件自己的样式和页面状态。
        if (loaded && scripts) LaunchedEffect(dark) {
            val scheme = if (dark) "dark" else "light"
            val text = if (dark) "#ffffff" else "#101010"
            web.evaluateJavascript(
                "document.documentElement.style.setProperty('--lw-scheme', '$scheme');" +
                    "document.documentElement.style.setProperty('--lw-text', '$text');", null)
        }
        val size = if (pageKey != null) Modifier.fillMaxWidth().pageSize(pageKey, page.visualReady.value) else Modifier.fillMaxSize()
        // onPause 不会停止 Compose 录制 WebView 的绘制指令。
        val viewport = if (paused) size.drawWithContent { } else size
        val onBounds = bridge?.onBounds
        AndroidView(factory = {
            WebStats.add(stats)
            if (loaded) {
                stats.restores++
                WebStats.restores++
                PluginLog.write(log, "恢复缓存页面")
                page.visibility(true, true)
                web
            } else web.apply {
                stats.status = when {
                    preloading -> "预加载"
                    background -> "角色脚本"
                    inlinePage -> "可见"
                    else -> "全屏"
                }
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT,
                    if (inlinePage) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT)
                setBackgroundColor(Color.TRANSPARENT)
                settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = !allowNetwork
                    javaScriptEnabled = scripts
                    domStorageEnabled = scripts && session != null
                    setSupportMultipleWindows(true)
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        if (page.retired) return true
                        val line = message.message()
                        if (onBounds != null && line.startsWith("lumina:bounds:")) {
                            val edges = line.removePrefix("lumina:bounds:").split(',', limit = 5).map { it.toIntOrNull() ?: return true }
                            if (edges.size == 4) {
                                val bounds = IntRect(edges[0], edges[1], edges[2], edges[3])
                                onBounds(bounds.intersect(IntRect(0, 0, web.width, web.height)))
                            }
                            return true
                        }
                        val level = when (message.messageLevel()) {
                            ConsoleMessage.MessageLevel.ERROR -> "ERROR"
                            ConsoleMessage.MessageLevel.WARNING -> "WARN"
                            ConsoleMessage.MessageLevel.DEBUG -> "DEBUG"
                            else -> "INFO"
                        }
                        if (level == "ERROR") {
                            session?.reportScriptError(line, source)
                            if (background && session?.webErrors?.containsKey(source) == true) {
                                session.allowInlinePages(failed = true)
                            }
                        }
                        PluginLog.write(log, "行 ${message.lineNumber()}  $line", level)
                        return true
                    }
                }
                // 自动操作仅开放给当前会话已授权的角色脚本，消息页面仍需用户手势。
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (page.retired || url == "https://reset.lumina.invalid/") return
                        PluginLog.write(log, "加载完成")
                        if (stats.reuses > 0) view.clearHistory()
                        loaded = true
                        if (!page.waitingForPanel) reveal()
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (page.retired) return
                        PluginLog.write(log, "资源加载失败 HTTP ${response.statusCode}", "WARN")
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (page.retired || !request.isForMainFrame || !view.isAttachedToWindow || stats.status == "预加载") return true
                        val uri = request.url
                        if (uri.scheme == "lumina" && uri.host == "prepared") {
                            val id = uri.getQueryParameter("id")?.toIntOrNull() ?: return true
                            page.pendingPrompts[id]?.let { result ->
                                val _ = runCatching { Json.parseToJsonElement(requireNotNull(uri.getQueryParameter("messages"))).jsonArray }
                                    .fold(result::complete, result::completeExceptionally)
                            }
                        } else if (uri.scheme == "lumina" && uri.host == "signal" && page.script != null) {
                            uri.getQueryParameter("event")?.let { session?.relay(it) }
                        } else if (uri.scheme == "lumina" && uri.host == "tavern") {
                            val payload = uri.getQueryParameter("action") ?: return true
                            val values = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return true
                            val clicked = request.hasGesture() || (background && session?.scriptsAuthorized == true)
                            val batch = values["requests"] as? JsonArray
                            if (batch != null) page.requests?.accept(batch, clicked)
                            val action = values - "requests"
                            if (action.isNotEmpty() && (clicked || background)) {
                                val allowed = if (clicked) action else action - "draft" - "opening" - "send" - "trigger"
                                page.action?.invoke(JsonObject(allowed).toString())
                            }
                        } else if (request.hasGesture() || background) {
                            parseViewAction(uri.toString())?.let { onClick?.invoke(it) }
                        }
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        // 主文档来自 loadDataWithBaseURL，页面发起的跳转已由 shouldOverrideUrlLoading 处理。
                        if (page.retired || request.isForMainFrame) return null
                        val url = request.url.toString()
                        if (url.startsWith(LibraryOrigin)) {
                            if (url == SnapshotUrl) {
                                // 仅当前 WebView 的初始化脚本读取一次，后续请求走本地 404。
                                page.initialScript.getAndSet(null)?.let { stream ->
                                    return WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
                                        mapOf("Cache-Control" to "no-store"), stream)
                                }
                            }
                            val module = url.removePrefix("${LibraryOrigin}esm/")
                            if (moduleDependency(module) in dependencies) {
                                tavernModuleSource(module)?.let { source ->
                                    return WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
                                        mapOf("Access-Control-Allow-Origin" to "*"), source.byteInputStream())
                                }
                            }
                            val lib = libraries.keys.firstOrNull { it in dependencies && url == it.url }
                            if (lib != null) {
                                val bytes = libraries.getValue(lib).value
                                stats.resources[lib] = bytes.size
                                return WebResourceResponse("application/javascript", "UTF-8", bytes.inputStream()).apply {
                                    if (lib == WebDependency.Vue) responseHeaders = mapOf("Access-Control-Allow-Origin" to "*")
                                }
                            }
                            return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), "".byteInputStream())
                        }
                        if (allowNetwork && request.url.scheme == "https") return null
                        // loadDataWithBaseURL 的主文档也可能以 data: 请求进入拦截器。
                        if (request.url.scheme == "data") return null
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), "".byteInputStream())
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (page.retired) return
                        PluginLog.write(log, "资源加载失败 · ${error.errorCode}", "ERROR")
                        if (request.isForMainFrame) failed = true
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        if (page.retired) return true
                        PluginLog.write(log, "网页渲染进程退出", "ERROR")
                        failed = true
                        return true
                    }
                }
            }
        }, modifier = viewport, onRelease = {
            page.action = null
            if (pageKey != null && cache != null && scripts == currentScripts &&
                session?.pageSizes?.isCurrent(pageKey.reply) == true) cache.recycle(pageKey, page)
            else page.release()
        })
    }
}
