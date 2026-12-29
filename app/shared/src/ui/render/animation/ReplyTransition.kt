package io.github.kineks0_0.luminaweave.ui.render.animation

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.theme.ReplyDefocusMillis
import io.github.kineks0_0.luminaweave.ui.theme.ReplyFocusMillis
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// 预排版不撑高气泡，也不暴露第二份可访问文本。
internal fun BoxScope.behindPreview() = Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
    .drawWithContent { }.clearAndSetSemantics { }

@Composable
internal fun rememberReplyTransition(id: Int): ReplyTransition? {
    val scale = LocalMotionScale.current
    if (scale <= 0 || LocalStreamingAnimation.current == StreamingAnimation.None) return null
    val scope = rememberCoroutineScope()
    return remember(id, scale) { ReplyTransition(scope, ReplyFocusMillis * scale) }
}

internal class ReplyTransition(private val scope: CoroutineScope, private val duration: Int) {
    private var coordinates: LayoutCoordinates? = null
    private var progress by mutableFloatStateOf(1f)
    private val playing by derivedStateOf { progress < 1f }

    // 保留上一帧文本块的实际换行位置。排版完成后，新块会替换同一偏移的记录。
    inner class Region(private val offset: Int) {
        var layout: TextLayoutResult? = null
        lateinit var position: LayoutCoordinates
        private var origin = Offset.Zero
        private var height = 0
        val modifier = Modifier.onPlaced {
            position = it
            height = it.size.height
            origin = coordinates?.localPositionOf(it, Offset.Zero) ?: Offset.Zero
            regions[offset] = this
        }

        fun bounds(start: Int, end: Int): Rect? {
            val text = layout
            if (text == null) {
                if (start != offset) return null
                return Rect(0f, origin.y, Float.MAX_VALUE, origin.y + height)
            }
            val limit = minOf(end - offset, text.layoutInput.text.length)
            if (limit <= start - offset) return null
            return text.getPathForRange(start - offset, limit).getBounds().translate(origin)
        }
    }

    private val regions = mutableMapOf<Int, Region>()
    @Composable
    fun region(offset: Int) = remember(this, offset) { Region(offset) }

    private var effect: () -> Rect? = { null }

    fun replace(start: Int, end: Int, visible: Int, newEnd: Int = end) {
        if (coordinates == null || progress < 1f) return
        val entry = regions.entries.asSequence().filter { it.key <= start }.maxByOrNull { it.key }
        if (entry == null) {
            if (start != 0 || end != visible) return
            effect = { Rect(0f, 0f, Float.MAX_VALUE, Float.MAX_VALUE) }
        } else {
            val offset = entry.key
            val before = entry.value.bounds(start, end)
            // 新排版在提交之后才可用。插入只取新字范围，删除只取旧字范围。
            effect = {
                val after = regions[offset]?.bounds(start, newEnd)
                when {
                    after == null -> before
                    before == null -> after
                    else -> Rect(minOf(before.left, after.left), minOf(before.top, after.top),
                        maxOf(before.right, after.right), maxOf(before.bottom, after.bottom))
                }
            }
        }
        progress = 0f
        scope.launch {
            animate(0f, 1f, animationSpec = tween(duration, easing = LinearEasing)) { value, _ -> progress = value }
        }
    }

    @Composable
    fun modifier(): Modifier {
        // 旧帧只保留绘制指令，不重复挂载网页、卡片或消息操作。
        val last = rememberGraphicsLayer()
        return Modifier.onPlaced { placed ->
            coordinates = placed
            regions.values.removeAll { !it.position.isAttached }
        }.drawWithCache {
            if (!playing) return@drawWithCache onDrawWithContent {
                last.record { this@onDrawWithContent.drawContent() }
                drawLayer(last)
            }
            val rect = effect() ?: return@drawWithCache onDrawWithContent { drawContent() }
            val outgoing = obtainGraphicsLayer()
            val incoming = obtainGraphicsLayer()
            onDrawWithContent {
                val position = coordinates ?: return@onDrawWithContent
                // 超长回复只为屏幕内的片段分配模糊图层，旧内容仍按原来的高度绘制。
                val screenTop = -position.positionInRoot().y.toInt()
                val top = maxOf(screenTop, rect.top.toInt())
                val bottom = minOf(screenTop + position.findRootCoordinates().size.height, rect.bottom.toInt())
                if (bottom <= top) return@onDrawWithContent drawContent()
                val bounds = IntSize(maxOf(last.size.width, size.width.toInt()), bottom - top)
                val left = rect.left.coerceAtLeast(0f)
                val right = rect.right.coerceAtMost(bounds.width.toFloat())
                val leaving = (1f - progress * ReplyFocusMillis / ReplyDefocusMillis).coerceAtLeast(0f)
                clipRect(left, top.toFloat(), right, bottom.toFloat(), clipOp = ClipOp.Difference) {
                    this@onDrawWithContent.drawContent()
                }
                clipRect(left, top.toFloat(), right, bottom.toFloat()) {
                    drawFocused(outgoing, bounds, top, leaving) { drawLayer(last) }
                    drawFocused(incoming, bounds, top, progress) { this@onDrawWithContent.drawContent() }
                }
            }
        }
    }
}

// 旧字先散焦，新字先恢复浓度，再收清笔画。
private fun DrawScope.drawFocused(
    layer: GraphicsLayer, bounds: IntSize, top: Int, focus: Float, content: DrawScope.() -> Unit
) {
    if (focus <= 0f) return
    val opacity = (focus / .86f).coerceAtMost(1f)
    layer.alpha = opacity * opacity * (3f - 2f * opacity)
    val radius = 7.dp.toPx() * (1f - focus.pow(1.6f))
    layer.renderEffect = if (radius < .75f) null else
        BlurEffect(radius, radius, TileMode.Decal).takeIf { it.isSupported() }
    layer.record(size = bounds) { translate(top = -top.toFloat(), block = content) }
    translate(top = top.toFloat()) { drawLayer(layer) }
}
