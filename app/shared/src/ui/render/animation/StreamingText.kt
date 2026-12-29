package io.github.kineks0_0.luminaweave.ui.render.animation

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalStreamingAnimation = staticCompositionLocalOf { StreamingAnimation.Blur }
internal val LocalPendingReveals = staticCompositionLocalOf<MutableIntState?> { null }

internal const val CursorId = "stream_cursor"

internal data class FadeSegment(val start: Int, val end: Int, val bornNanos: Long = -1L, val layerStart: Long = -1L)

@Composable
internal fun FadeStreamingText(
    content: AnnotatedString,
    messageId: Int,
    previous: Int,
    startOffset: Int,
    visible: Int,
    style: TextStyle,
    motionScale: Int,
    blur: Boolean,
    onTextLayout: (TextLayoutResult) -> Unit,
    cursor: Boolean = true
) {
    val duration = if (blur) BlurRevealMillis else TransitionMillis
    val durationNanos = duration * motionScale * 1_000_000L
    var prevLength by remember(messageId) { mutableIntStateOf(previous) }
    val segments = remember(messageId) { mutableStateListOf<FadeSegment>() }
    var frameNanos by remember(messageId) { mutableLongStateOf(0L) }
    var animating by remember(messageId) { mutableStateOf(false) }

    // 正文和各个单元格可以同时渐显。只有最后一个组件播完或离开时，整条回复才可交接。
    val pending = LocalPendingReveals.current
    if (pending != null && startOffset < visible && (animating || visible > prevLength)) {
        DisposableEffect(pending) {
            pending.intValue++
            onDispose { pending.intValue-- }
        }
    }

    SideEffect {
        if (visible < prevLength) {
            segments.clear()
            prevLength = visible
            animating = false
        } else if (visible > prevLength) {
            segments.add(FadeSegment(prevLength, visible))
            prevLength = visible
            animating = true
        }
    }

    LaunchedEffect(messageId, animating, durationNanos) {
        if (!animating) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                frameNanos = now
                for (i in segments.indices) {
                    if (segments[i].bornNanos < 0L) {
                        // 相邻分片共用固定起点的模糊层，透明度和位移仍按各自的到达时间计算。
                        val layer = segments.getOrNull(i - 1)?.layerStart
                        val start = if (layer != null && now - layer < durationNanos / 6) layer else now
                        segments[i] = segments[i].copy(bornNanos = now, layerStart = start)
                    }
                }
                segments.removeAll { now - it.bornNanos >= durationNanos }
                if (segments.isEmpty()) animating = false
            }
            if (!animating) break
        }
    }

    val inlineContent = if (cursor) rememberStreamCursorContent(bar = false, animated = true, color = style.color) else emptyMap()
    val committed = prevLength.coerceIn(startOffset, visible)
    fun progress(start: Long): Float {
        if (start < 0L) return 0f
        val raw = ((frameNanos - start).toFloat() / durationNanos).coerceIn(0f, 1f)
        return if (blur) raw * (2f - raw) else MotionEasing.transform(raw)
    }
    if (blur) {
        val runs = buildList {
            for (seg in segments) {
                val start = maxOf(seg.start, startOffset)
                val end = minOf(seg.end, committed)
                if (start < end) add(seg.copy(start = start - startOffset, end = end - startOffset))
            }
            if (committed < visible) add(FadeSegment(committed - startOffset, visible - startOffset))
        }
        BlurStreamingText(content, style, inlineContent, runs, onTextLayout) { progress(it) }
        return
    }
    val color = if (style.color != Color.Unspecified) style.color else Ink
    // 文字和光标随末段内容生成。渐显帧只更换仍在动画中的颜色范围。
    val annotated = if (segments.isEmpty() && committed == visible) content else {
        val marker = if (!cursor) null else remember(content.length) {
            val mark = content.getStringAnnotations(0, content.length).single()
            AnnotatedString.Range(StringAnnotation(mark.item), mark.start, mark.end, mark.tag)
        }
        AnnotatedString(content.text, annotations = buildList {
            if (!cursor) addAll(content.spanStyles)
            fun shade(start: Int, end: Int, progress: Float) {
                val span = SpanStyle(color = color.copy(alpha = color.alpha * (.28f + .72f * progress)))
                add(AnnotatedString.Range(span, start - startOffset, end - startOffset))
            }
            for (seg in segments) {
                val start = maxOf(seg.start, startOffset)
                val end = minOf(seg.end, committed)
                if (start >= end) continue
                shade(start, end, progress(seg.bornNanos))
            }
            if (committed < visible) shade(committed, visible, 0f)
            if (marker != null) add(marker)
        })
    }
    BasicText(annotated, style = style, inlineContent = inlineContent, onTextLayout = onTextLayout)
}

@Composable
internal fun rememberStreamCursorContent(bar: Boolean, animated: Boolean, color: Color): Map<String, InlineTextContent> {
    val motionScale = LocalMotionScale.current
    val useAnim = animated && motionScale > 0
    return remember(bar, useAnim, motionScale, color) {
        mapOf(
            CursorId to InlineTextContent(
                Placeholder(
                    width = if (bar) 10.sp else 14.sp,
                    height = 18.sp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
                )
            ) {
                if (bar) {
                    val alpha = if (useAnim) {
                        val transition = rememberInfiniteTransition()
                        val v by transition.animateFloat(
                            initialValue = 1f,
                            targetValue = 0.2f,
                            animationSpec = infiniteRepeatable(
                                tween(480 * motionScale, easing = MotionEasing),
                                RepeatMode.Reverse
                            )
                        )
                        v
                    } else 0.85f
                    Box(Modifier.fillMaxSize().padding(start = 3.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.width(2.dp).height(16.dp).alpha(alpha).background(color))
                    }
                } else {
                    val scale: Float
                    val alpha: Float
                    if (useAnim) {
                        val transition = rememberInfiniteTransition()
                        val pulse by transition.animateFloat(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                tween(650 * motionScale, easing = MotionEasing),
                                RepeatMode.Reverse
                            )
                        )
                        scale = 0.78f + 0.28f * pulse
                        alpha = 0.45f + 0.55f * pulse
                    } else {
                        scale = 1f
                        alpha = 0.65f
                    }
                    Box(Modifier.fillMaxSize().padding(start = 3.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    this.alpha = alpha
                                }
                                .background(color, CircleShape)
                        )
                    }
                }
            }
        )
    }
}
