package io.github.kineks0_0.luminaweave.ui.plugins

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.webkit.WebView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.TavernSession
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameSize
import io.github.kineks0_0.luminaweave.domain.plugin.WebPreview
import io.github.kineks0_0.luminaweave.ui.theme.SectionTextStyle
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

// 主线程分帧取图，后台串行压缩。最多两张在用，空闲时只保留一张复用。
private object FrameBuffers {
    var waiting = 0
    private var spare: Bitmap? = null
    private var busy = 0
    private var lastFrame = -1L

    @Synchronized
    fun acquire(frame: Long, width: Int, height: Int): Bitmap? {
        if (busy >= 2 || frame == lastFrame) return null
        lastFrame = frame
        busy++
        val bitmap = spare
        spare = null
        if (bitmap != null && bitmap.width == width && bitmap.height == height) {
            bitmap.eraseColor(0)
            return bitmap
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    @Synchronized
    fun release(image: Bitmap) {
        busy--
        spare = image
    }
}

// 先登记尺寸和待写任务，快速滚回时直接等这一帧，避免重新加载。
internal fun captureFrame(
    web: WebView, id: PageKey, html: String, session: TavernSession, stats: PageStats, done: () -> Unit = {}
): Job? {
    val key = id.frame ?: return null
    val width = web.width
    val height = web.height
    if (width <= 0 || height <= 0 || web.contentHeight == 0) return null
    // 批量退出时优先保存最近使用的网页，避免整池 WebView 等待压缩。
    if (FrameBuffers.waiting >= 8) {
        WebStats.skippedFrames++
        return null
    }
    val size = WebFrameSize(width, height, id.reply.profile)
    val scale = minOf(1f, 960f / width, 1440f / height)
    val metrics = stats.snapshot
    var buffer: Bitmap? = null
    fun finishCapture() {
        FrameBuffers.waiting--
        done()
    }
    val job = session.frames.save(key, size, html, prepare = {
        while (buffer == null) {
            val frame = awaitFrame()
            val start = System.nanoTime()
            val image = FrameBuffers.acquire(frame, (width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1)) ?: continue
            buffer = image
            val canvas = Canvas(image)
            canvas.scale(scale, scale)
            canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(canvas)
            metrics.draw = System.nanoTime() - start
            WebStats.lastSnapshot = metrics
            finishCapture()
        }
    }) {
        val begin = System.nanoTime()
        @Suppress("DEPRECATION")
        ByteArrayOutputStream().use {
            requireNotNull(buffer).compress(Bitmap.CompressFormat.WEBP, 85, it)
            metrics.bytes = it.size()
            metrics.encode = System.nanoTime() - begin
            it.toByteArray()
        }
    } ?: return null
    FrameBuffers.waiting++
    job.invokeOnCompletion {
        buffer?.let(FrameBuffers::release) ?: finishCapture()
    }
    return job
}

@Composable
internal fun FrameHost(
    id: PageKey, key: WebFrameKey, html: String, session: TavernSession,
    preview: WebPreview, available: Boolean, scrolling: Boolean, width: Int,
    live: @Composable (ready: () -> Unit, release: () -> Unit) -> Unit
) {
    var manual by remember(id, width) { mutableStateOf(false) }
    val stored = remember(id, manual, width) {
        session.frames.sizes[key]?.takeIf { (!available || manual) && it.width == width && it.layout == id.reply.profile }
    }
    var started by remember(id, manual, width) { mutableStateOf(!manual && (available || stored == null && preview.loadMissing)) }
    var ready by remember(id, manual, width) { mutableStateOf(false) }
    var image by remember(id, manual, width) { mutableStateOf<Bitmap?>(null) }
    var checked by remember(id, manual, width) { mutableStateOf(false) }
    LaunchedEffect(id, manual, ready, width) {
        if (ready || (stored == null && !manual)) {
            image = null
            return@LaunchedEffect
        }
        val bytes = session.frames.read(key, html)
        image = bytes?.let { withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) } }
        if (image != null) {
            WebStats.frameHits++
            if (stored != null && id.reply.height(id.index, width) == null) {
                id.reply.record(id.index, IntSize(width, stored.height))
            }
        }
        checked = true
        if (image == null && !manual && preview.loadMissing) started = true
    }
    if (stored != null && !started && !manual && !scrolling && LocalWindowInfo.current.isWindowFocused) {
        val latest = session.chat.messages.lastOrNull()?.id == key.message
        preview.delayMillis(latest, id.fromEnd)?.let { wait ->
            if (image != null || wait == 0L && preview.loadMissing) LaunchedEffect(id, wait) {
                delay(wait)
                started = true
            }
        }
    }
    Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
        if (started) live({ ready = true }, { manual = true; started = false; ready = false })
        if (!ready && (stored != null || manual || !started)) {
            Box(Modifier.fillMaxWidth().pageSize(id, ready = false)
                .clickable(enabled = !started, onClickLabel = "恢复网页") { started = true }) {
                image?.let { Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds) }
                val label = when {
                    started -> "加载中"
                    image != null -> "已回收"
                    stored == null || checked -> "点击加载网页"
                    else -> "读取快照"
                }
                Text(label,
                    Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Color.White, style = SectionTextStyle)
            }
        }
    }
}
