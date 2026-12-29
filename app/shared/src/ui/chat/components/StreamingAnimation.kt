package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.components.StreamingMarkdownPrefix
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.PI
import kotlin.math.sin

internal val LocalStreamingAnimation = staticCompositionLocalOf { StreamingAnimation.Blur }
internal val LocalSmoothStreaming = staticCompositionLocalOf { false }
internal val LocalStreamingFollow = compositionLocalOf { StreamingFollow.Spring }

private const val CursorId = "stream_cursor"
private const val StreamBlockSize = 768

private data class FadeSegment(val start: Int, val end: Int, val bornNanos: Long = -1L, val layerStart: Long = -1L)

@Composable
internal fun Modifier.streamingHeight(): Modifier {
    if (LocalStreamingFollow.current != StreamingFollow.Height) return this
    val scale = LocalMotionScale.current
    return if (scale <= 0) this else fillMaxWidth().animateContentSize(
        tween(FeedbackMillis * 2 * scale, easing = FastOutLinearInEasing)
    )
}

@Composable
internal fun WaitingIndicator(modifier: Modifier = Modifier) {
    val style = LocalStreamingAnimation.current
    val motionScale = LocalMotionScale.current
    if (style == StreamingAnimation.None || motionScale <= 0) {
        Text("●", modifier, color = Muted)
        return
    }
    val transition = rememberInfiniteTransition()
    val period = 960 * motionScale
    Row(
        modifier.padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until 3) {
            val phase by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(period, easing = LinearEasing),
                    initialStartOffset = StartOffset(i * (period / 6))
                )
            )
            val wave = (sin(phase * 2f * PI.toFloat()) + 1f) * 0.5f
            val dotScale = 0.72f + 0.36f * wave
            val dotAlpha = 0.28f + 0.62f * wave
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer {
                        scaleX = dotScale
                        scaleY = dotScale
                        alpha = dotAlpha
                    }
                    .background(Muted, CircleShape)
            )
        }
    }
}

@Composable
internal fun ThinkingTitle(label: String, streaming: Boolean, modifier: Modifier = Modifier) {
    val style = LocalStreamingAnimation.current
    val motionScale = LocalMotionScale.current
    if (!streaming || style == StreamingAnimation.None || motionScale <= 0) {
        Text(label, modifier, style = SectionTextStyle)
        return
    }
    val transition = rememberInfiniteTransition()
    val shift by transition.animateFloat(
        initialValue = -0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400 * motionScale, easing = LinearEasing)
        )
    )
    val highlight = Ink
    val base = if (Muted == highlight) highlight.copy(alpha = .8f) else Muted
    val brush = Brush.linearGradient(
        colorStops = arrayOf(
            (shift - 0.35f).coerceIn(0f, 1f) to base,
            shift.coerceIn(0f, 1f) to highlight,
            (shift + 0.35f).coerceIn(0f, 1f) to base
        ),
        start = Offset.Zero,
        end = Offset(240f, 0f)
    )
    Text(label, modifier, style = SectionTextStyle.copy(brush = brush))
}

@Composable
internal fun StreamingReplyText(
    text: String,
    messageId: Int,
    modifier: Modifier = Modifier,
    progress: MutableIntState = remember(messageId) { mutableIntStateOf(0) },
    reasoning: Boolean = false,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    val anim = LocalStreamingAnimation.current
    val smooth = LocalSmoothStreaming.current
    val motionScale = LocalMotionScale.current
    val baseStyle = LocalTextStyle.current.merge(
        if (reasoning) SummaryTextStyle.copy(color = Muted) else LocalStyles.current.message(false)
    )
    val previous = remember(messageId) { progress.intValue }
    val visible = rememberPacedLength(text, messageId, smooth, motionScale, progress)
    val effective = if (motionScale <= 0) StreamingAnimation.None else anim

    @Composable fun segment(source: String, end: Int, offset: Int, complete: Boolean) {
        val first = if (reasoning) 0 else key(messageId) { StreamingMarkdownPrefix(source, end, baseStyle) }
        val gap = if (reasoning) 0 else LocalParagraphGap.current
        val blocks = remember(messageId, gap) { StreamBlocks(StreamBlockSize, gap > 0) }
        blocks.update(source, first, end)
        val start = blocks.tail
        if (blocks.complete.isNotEmpty()) {
            CompletedStreamBlocks(blocks.complete, baseStyle, gap, blocks.trailingGap)
        }
        val tail = if (gap > 0 && start != first) baseStyle.blockStyle(false, true) else baseStyle
        if (complete) {
            if (start < end) Text(remember(source, start) { source.substring(start) }, style = tail)
            return
        }
        // 末段只有文字和内联光标，用现有消息样式直接绘制，省去逐帧重建链接样式。
        val bar = effective == StreamingAnimation.Typewriter
        val content = remember(source, start, end, bar) {
            buildAnnotatedString {
                append(source, start, end)
                appendInlineContent(CursorId, if (bar) "▏" else "●")
            }
        }
        if (effective == StreamingAnimation.Fade || effective == StreamingAnimation.Blur) {
            FadeStreamingText(content, messageId, (previous - offset).coerceAtLeast(0), start, end,
                tail, motionScale, effective == StreamingAnimation.Blur, onTextLayout)
        } else {
            val cursor = rememberStreamCursorContent(bar, effective != StreamingAnimation.None, tail.color)
            BasicText(content, style = tail, inlineContent = cursor, onTextLayout = onTextLayout)
        }
    }
    val parts = remember(text, reasoning) { if (!reasoning && HtmlSlot in text) text.split(HtmlSlot) else null }
    if (parts == null) {
        Column(Modifier.streamingHeight().then(modifier)) { segment(text, visible, 0, false) }
        return
    }
    Column(Modifier.streamingHeight().then(modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var offset = 0
        for ((index, part) in parts.withIndex()) {
            val complete = visible > offset + part.length
            val body = remember(part) { part.trimStart() }
            val start = offset + part.length - body.length
            val source = if (complete) remember(body) { body.trimEnd() } else body
            val end = (visible - start).coerceAtMost(source.length)
            if (end > 0) key(index) {
                Column(webParagraph()) { segment(source, end, start, complete) }
            }
            if (!complete) break
            HtmlCodeLine()
            offset += part.length + 1
        }
    }
}

@Composable
private fun CompletedStreamBlocks(blocks: List<String>, style: TextStyle, gap: Int, trailingGap: Boolean) {
    for ((index, block) in blocks.withIndex()) {
        Text(block, style = if (gap > 0) style.blockStyle(index == 0, false) else style)
        if (gap > 0 && (blocks.getOrNull(index + 1)?.startsWith('\n') ?: trailingGap)) {
            Spacer(Modifier.height(gap.dp))
        }
    }
}

@Composable
private fun rememberPacedLength(
    text: String,
    messageId: Int,
    enabled: Boolean,
    motionScale: Int,
    progress: MutableIntState
): Int {
    if (!enabled || motionScale <= 0) {
        SideEffect { progress.intValue = text.length }
        return text.length
    }
    var revealed by progress
    val latestText by rememberUpdatedState(text)

    LaunchedEffect(messageId, motionScale) {
        var lastNanos = 0L
        var carry = 0f
        snapshotFlow { latestText }.collect {
            if (revealed > latestText.length) revealed = latestText.length
            if (revealed >= latestText.length) {
                lastNanos = 0L
                carry = 0f
                return@collect
            }
            while (revealed < latestText.length) {
                withFrameNanos { now ->
                    val target = latestText
                    if (revealed > target.length) {
                        revealed = target.length
                        return@withFrameNanos
                    }
                    val backlog = target.length - revealed
                    if (backlog <= 0) return@withFrameNanos
                    val dtSec = if (lastNanos == 0L) 1f / 60f
                    else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.08f)
                    lastNanos = now
                    val cps = when {
                        backlog > 80 -> backlog * 12f
                        backlog > 24 -> 42f + backlog * 1.8f
                        else -> 28f + backlog * 1.2f
                    } / motionScale.coerceAtLeast(1)
                    carry += cps * dtSec
                    val step = carry.toInt()
                    if (step > 0) {
                        carry -= step
                        var next = (revealed + step).coerceAtMost(target.length)
                        if (next < target.length && target[next - 1].isHighSurrogate()) {
                            next = (next + 1).coerceAtMost(target.length)
                        }
                        revealed = next
                    }
                }
            }
            lastNanos = 0L
            carry = 0f
        }
    }

    val end = revealed.coerceIn(0, text.length)
    return if (end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
}

@Composable
private fun FadeStreamingText(
    content: AnnotatedString,
    messageId: Int,
    previous: Int,
    startOffset: Int,
    visible: Int,
    style: TextStyle,
    motionScale: Int,
    blur: Boolean,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val duration = if (blur) BlurRevealMillis else TransitionMillis
    val durationNanos = duration * motionScale * 1_000_000L
    var prevLength by remember(messageId) { mutableIntStateOf(previous) }
    val segments = remember(messageId) { mutableStateListOf<FadeSegment>() }
    var frameNanos by remember(messageId) { mutableLongStateOf(0L) }
    var animating by remember(messageId) { mutableStateOf(false) }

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

    val inlineContent = rememberStreamCursorContent(bar = false, animated = true, color = style.color)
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
                if (start < end) add(BlurRun(start - startOffset, end - startOffset,
                    progress(seg.bornNanos), progress(seg.layerStart)))
            }
            if (committed < visible) add(BlurRun(committed - startOffset, visible - startOffset, 0f, 0f))
        }
        BlurStreamingText(content, style, inlineContent, runs, onTextLayout)
        return
    }
    val color = if (style.color != Color.Unspecified) style.color else Ink
    // 文字和光标随末段内容生成。渐显帧只更换仍在动画中的颜色范围。
    val annotated = if (segments.isEmpty() && committed == visible) content else {
        val cursor = remember(content.length) {
            val mark = content.getStringAnnotations(0, content.length).single()
            AnnotatedString.Range(StringAnnotation(mark.item), mark.start, mark.end, mark.tag)
        }
        AnnotatedString(content.text, annotations = buildList {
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
            add(cursor)
        })
    }
    BasicText(annotated, style = style, inlineContent = inlineContent, onTextLayout = onTextLayout)
}

@Composable
private fun rememberStreamCursorContent(bar: Boolean, animated: Boolean, color: Color): Map<String, InlineTextContent> {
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
