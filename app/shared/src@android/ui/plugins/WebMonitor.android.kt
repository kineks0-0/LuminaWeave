package io.github.kineks0_0.luminaweave.ui.plugins

import android.app.Activity
import android.content.ContextWrapper
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.webkit.WebView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebPreferences
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageStats
import io.github.kineks0_0.luminaweave.ui.components.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.components.RenderStage
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal class SnapshotStats {
    var draw = 0L
    @Volatile var encode = 0L
    @Volatile var bytes = 0
}

internal class PageStats(val view: WebView) {
    var snapshot = SnapshotStats()
    val id = ++WebStats.serial
    var source by mutableStateOf("")
    var full = false
    var status by mutableStateOf("")
    var start = 0L
    var creation = 0L
    var buildNanos = 0L
    var submitNanos = 0L
    var visualNanos = 0L
    var documentBytes = 0
    var helper = false
    val resources = ConcurrentHashMap<WebDependency, Int>()
    var measures = 0
    var measureNanos = 0L
    var restores = 0
    var reuses = 0
    var reloads = 0
    var release: (() -> Unit)? = null
    var reload: (() -> Unit)? = null
    var animationRate by mutableStateOf("—")
    var dom by mutableStateOf("—")
    var heap by mutableStateOf("—")
    val idle get() = status.startsWith("离屏") || source.isEmpty()

    fun begin(at: Long, label: String, fullScreen: Boolean, revision: Int) {
        snapshot = SnapshotStats()
        start = at
        creation = System.nanoTime() - at
        source = label
        full = fullScreen
        reloads = revision
        restores = 0
        measures = 0
        measureNanos = 0
        buildNanos = 0
        submitNanos = 0
        visualNanos = 0
        documentBytes = 0
        resources.clear()
        animationRate = "—"
        dom = "—"
        heap = "—"
    }

    fun sampleDocument() {
        if (idle || visualNanos == 0L || !view.settings.javaScriptEnabled) return
        val generation = start
        view.evaluateJavascript("""
            (function() {
                var probe = window.__lwFrameProbe;
                var now = performance.now();
                var fps = probe && probe.count ? Math.round(probe.count * 1000 / (now - probe.start)) : null;
                if (probe) cancelAnimationFrame(probe.frame);
                probe = window.__lwFrameProbe = {start: now, count: 0};
                function tick(t) {
                    probe.count++;
                    if (t - now < ${WebStats.interval}) probe.frame = requestAnimationFrame(tick);
                }
                probe.frame = requestAnimationFrame(tick);
                return [document.getElementsByTagName('*').length, document.images.length,
                    performance.memory && performance.memory.usedJSHeapSize, fps];
            })()
        """.trimIndent()) { raw ->
            if (generation != start || !WebStats.sampling) return@evaluateJavascript
            val values = runCatching { Json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return@evaluateJavascript
            if (values.size == 4) {
                animationRate = values[3].jsonPrimitive.intOrNull?.toString() ?: "—"
                dom = "${values[0]} / ${values[1]}"
                heap = values[2].jsonPrimitive.longOrNull?.let { "${it / 1024} KB" } ?: "—"
            }
        }
    }
}

internal object WebStats {
    var serial = 0
    var measurements = 0L
    var developer by mutableStateOf(false)
    var interval by mutableIntStateOf(1000)
    var overlay = false
    var panels = 0
    val sampling get() = developer && (overlay || panels > 0)
    val pages = mutableListOf<PageStats>()
    var restores = 0
    var lastSnapshot = SnapshotStats()
    var skippedFrames = 0
    var frameHits = 0
    var fresh = 0
    var reused = 0
    fun add(stats: PageStats) {
        if (stats !in pages) pages.add(stats)
    }
    fun remove(view: WebView) {
        pages.removeAll { it.view === view }
    }
}

@Composable
internal actual fun WebStatsButton(source: String, fullScreen: Boolean) {
    if (!WebStats.developer || (!fullScreen && LocalTavernWeb.current.height == null)) return
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("性能详细") }
    if (open) PageDetails(source, fullScreen) { open = false }
}

private fun RenderStage<*, *>.summary() = "$hits / $diskHits / $misses · $hitRate% · ${ms(lastNanos)}"

private fun ms(nanos: Long) = if (nanos == 0L) "—" else "%.2f ms".format(nanos / 1e6)

@Composable
private fun Metric(name: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(name, Modifier.weight(1f), style = RowTextStyle)
        Text(value, style = RowTextStyle)
    }
}

@Composable
private fun PageDetails(source: String, full: Boolean, instance: Int? = null, close: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var rate by remember { mutableIntStateOf(0) }
    val page = remember(tick, source, full, instance) {
        WebStats.pages.lastOrNull { it.source == source && it.full == full && (instance == null || instance == it.id) }
    }
    DisposableEffect(page) {
        WebStats.panels++
        val generation = page?.start
        onDispose {
            WebStats.panels--
            if (page != null && page in WebStats.pages && !page.idle && page.start == generation && page.view.settings.javaScriptEnabled) {
                page.view.evaluateJavascript("if(window.__lwFrameProbe){cancelAnimationFrame(window.__lwFrameProbe.frame);delete window.__lwFrameProbe}", null)
            }
        }
    }
    LaunchedEffect(page, WebStats.interval) {
        while (true) {
            val count = page?.measures ?: 0
            val start = SystemClock.elapsedRealtime()
            page?.sampleDocument()
            delay(WebStats.interval.toLong())
            rate = (((page?.measures ?: 0) - count) * 1000L / (SystemClock.elapsedRealtime() - start)).toInt()
            tick++
        }
    }
    CardSheet("网页性能", close) {
        Text(source, style = SectionTextStyle)
        if (page == null) {
            Text("当前没有已加载的实例", style = NoteTextStyle)
            return@CardSheet
        }
        Metric("WebView #${page.id}", page.status)
        if (page.source.isNotEmpty()) {
            Metric("视口", "${page.view.width} × ${page.view.height} px")
            Metric("文档 / 依赖", "${page.documentBytes / 1024} / ${page.resources.values.sum() / 1024} KB")
            Metric("DOM 节点 / 图片", page.dom)
            Metric("JS 堆（可能共享）", page.heap)
            Metric("动画帧率（估算）", page.animationRate)
            HorizontalDivider()
            Metric("实例获取", ms(page.creation))
            Metric("文档准备", ms(page.buildNanos))
            Metric("加载提交", ms(page.submitNanos))
            Metric("首次可绘制", ms(page.visualNanos))
            Metric("高度测量", "$rate 次/s")
            Metric("平均测量耗时", ms(page.measureNanos / page.measures.coerceAtLeast(1)))
            if (page.snapshot.draw > 0) {
                Metric("截图 / 压缩", "${ms(page.snapshot.draw)} / ${ms(page.snapshot.encode)}")
                Metric("快照大小", "${page.snapshot.bytes / 1024} KB")
            }
            Metric("恢复 / 重载 / 复用", "${page.restores} / ${page.reloads} / ${page.reuses}")
            Metric("当前页面存续", "${(System.nanoTime() - page.start) / 1_000_000_000} s")
            HorizontalDivider()
            Text("已注入依赖", style = SectionTextStyle)
            Text(WebDependency.entries.filter { it in page.resources.keys || it == WebDependency.Helper && page.helper }
                .joinToString(" · ") { it.label }.ifEmpty { "—" }, style = RowTextStyle)
        }
        Row {
            page.reload?.let { action -> TextButton({ action(); close() }) { Text("重新加载") } }
            page.release?.let { action -> TextButton({ action(); close() }) { Text("释放实例") } }
        }
    }
}

@Composable
private fun Instances(close: () -> Unit) {
    var selected by remember { mutableStateOf<PageStats?>(null) }
    var pages by remember { mutableStateOf(WebStats.pages.toList()) }
    LaunchedEffect(WebStats.interval) {
        while (true) {
            pages = WebStats.pages.toList()
            delay(WebStats.interval.toLong())
        }
    }
    CardSheet("WebView 实例 · ${pages.size}", close) {
        for (page in pages) {
            Row(Modifier.fillMaxWidth().clickable { selected = page }.heightIn(min = ItemHeight),
                verticalAlignment = Alignment.CenterVertically) {
                Text("#${page.id}  ${page.source.removePrefix("酒馆 · ")}", Modifier.weight(1f), style = RowTextStyle)
                Text(page.status, style = NoteTextStyle)
            }
        }
        TextButton({
            WebStats.pages.filter { it.idle }.forEach { it.release?.invoke() }
            pages = WebStats.pages.toList()
        }, enabled = pages.any { it.idle }) { Text("释放全部离屏实例") }
    }
    selected?.let { PageDetails(it.source, it.full, it.id) { selected = null } }
}

private class FrameSample(val budget: Double) : Window.OnFrameMetricsAvailableListener {
    var frames = 0
    var slow = 0
    var nanos = 0L
    override fun onFrameMetricsAvailable(window: Window, metrics: FrameMetrics, dropped: Int) {
        val time = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        frames++
        nanos += time
        if (time > budget) slow++
    }
}

@Composable
internal actual fun WebMonitor(preferences: WebPreferences, developer: Boolean) {
    val enabled = developer && preferences.monitor
    SideEffect {
        WebStats.developer = developer
        MessageStats.enabled = enabled
        WebStats.overlay = enabled
        WebStats.interval = preferences.interval
    }
    DisposableEffect(Unit) {
        onDispose { WebStats.developer = false; WebStats.overlay = false; MessageStats.enabled = false }
    }
    if (!enabled) return
    val context = LocalContext.current
    val window = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
    } ?: return
    val cache = LocalRenderCache.current
    val sample = remember(window) { FrameSample(1e9 / (window.decorView.display?.refreshRate ?: 60f)) }
    DisposableEffect(window) {
        window.addOnFrameMetricsAvailableListener(sample, Handler(Looper.getMainLooper()))
        onDispose { window.removeOnFrameMetricsAvailableListener(sample) }
    }
    var expanded by remember(preferences.expanded) { mutableStateOf(preferences.expanded) }
    var list by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf("采样中…") }
    var detail by remember { mutableStateOf("") }
    LaunchedEffect(sample, preferences.interval, cache) {
        var measured = WebStats.measurements
        var before = SystemClock.elapsedRealtime()
        var cpu = Process.getElapsedCpuTime()
        while (true) {
            delay(preferences.interval.toLong())
            val pss = withContext(Dispatchers.IO) { Debug.getPss() / 1024 }
            val now = SystemClock.elapsedRealtime()
            val used = Process.getElapsedCpuTime()
            val elapsed = now - before
            val count = sample.frames.coerceAtLeast(1)
            val pages = WebStats.pages
            val active = pages.count { it.status == "可见" || it.status == "全屏" }
            val paused = pages.count { it.status == "离屏暂停" }
            val running = pages.count { it.status == "离屏运行" }
            val hits = WebStats.restores
            summary = "FPS ${sample.frames * 1000L / elapsed}   PSS $pss MB\n网页 ${pages.size} · 可见 $active"
            val last = pages.filter { it.submitNanos > 0 && it.source.isNotEmpty() }.maxByOrNull { it.start }
            detail = "平均 ${ms(sample.nanos / count)} · 慢帧 ${sample.slow * 100 / count}%\n" +
                "主进程 CPU ${(used - cpu) * 100 / elapsed}%\n离屏运行 $running · 暂停 $paused\n" +
                "预热 ${pages.count { it.status == "预热" }} · 复用 ${WebStats.reused}\n" +
                "缓存命中 ${hits * 100 / (hits + WebStats.fresh).coerceAtLeast(1)}%\n" +
                "快照命中 ${WebStats.frameHits} · 跳过 ${WebStats.skippedFrames}\n" +
                "最近截图 ${ms(WebStats.lastSnapshot.draw)} · 压缩 ${ms(WebStats.lastSnapshot.encode)}\n" +
                "消息处理 ${ms(MessageStats.textNanos)}\n" +
                (cache?.run {
                    "内存 / 磁盘 / 计算次数 · 最近计算\n" +
                        "正则 ${regex.summary()}\n网页识别 ${this.pages.summary()}\n" +
                        "Markdown 检测 ${detection.summary()}\n解析 ${markdown.summary()}\n"
                } ?: "") +
                "长文分段测量 ${ms(MessageStats.blockNanos)}\n" +
                "长文尺寸命中 ${cache?.plainSizes?.hits ?: 0} 次 · Markdown ${cache?.markdownSizes?.hits ?: 0} 次\n" +
                "最近获取 ${ms(last?.creation ?: 0)}\n" +
                "加载提交 ${ms(last?.submitNanos ?: 0)}\n" +
                "首次可绘制 ${ms(last?.visualNanos ?: 0)}\n" +
                "高度测量 ${(WebStats.measurements - measured) * 1000 / elapsed} 次/s"
            measured = WebStats.measurements
            sample.frames = 0
            sample.slow = 0
            sample.nanos = 0
            before = now
            cpu = used
        }
    }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        val maxX = (constraints.maxWidth - size.width).coerceAtLeast(0).toFloat()
        val maxY = (constraints.maxHeight - size.height).coerceAtLeast(0).toFloat()
        Surface(Modifier.offset { Offset(offset.x.coerceIn(0f, maxX), offset.y.coerceIn(0f, maxY)).round() }
            .onSizeChanged { size = it }.pointerInput(maxX, maxY) {
                detectDragGestures { change, delta ->
                    change.consume()
                    offset = Offset((offset.x + delta.x).coerceIn(0f, maxX), (offset.y + delta.y).coerceIn(0f, maxY))
                }
            }, shape = RoundedCornerShape(12.dp), color = PanelSurface, shadowElevation = 5.dp) {
            Column(Modifier.clickable { expanded = !expanded }.padding(10.dp)) {
                Text(summary, style = SectionTextStyle)
                if (expanded) {
                    Text(detail, style = SectionTextStyle)
                    TextButton({ list = true }) { Text("查看实例") }
                }
            }
        }
    }
    if (list) Instances { list = false }
}
