package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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

internal val LocalStreamingAnimation = staticCompositionLocalOf { StreamingAnimation.Fade }
internal val LocalSmoothStreaming = staticCompositionLocalOf { false }
internal val LocalStreamingFollow = compositionLocalOf { StreamingFollow.Spring }

private const val CursorId = "stream_cursor"
private const val StreamBlockSize = 768

private data class FadeSegment(val start: Int, val end: Int, val bornNanos: Long)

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
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    val anim = LocalStreamingAnimation.current
    val smooth = LocalSmoothStreaming.current
    val motionScale = LocalMotionScale.current
    val baseStyle = LocalTextStyle.current.merge(LocalStyles.current.message(false))
    val previous = remember(messageId) { progress.intValue }
    val paced = rememberPacedText(text, messageId, smooth, motionScale, progress)
    val effective = if (motionScale <= 0) StreamingAnimation.None else anim

    @Composable fun segment(text: String, paced: String, offset: Int, complete: Boolean) {
        // 仅在换行处固定已经写完的段落，渐显和光标更新只排版末段。
        var start = key(messageId) { StreamingMarkdownPrefix(text, paced.length, baseStyle) }
        val gap = LocalParagraphGap.current
        val first = start
        while (gap > 0 || paced.length - start > StreamBlockSize) {
            val end = blockEnd(paced, start, StreamBlockSize, gap > 0)
            if (end < 0) break
            val style = if (gap > 0) baseStyle.blockStyle(start == first, false) else baseStyle
            Text(paced.substring(start, end), style = style)
            start = end + 1
            if (gap > 0 && paced.getOrNull(start) == '\n') Spacer(Modifier.height(gap.dp))
        }
        val tail = if (gap > 0 && start != first) baseStyle.blockStyle(false, true) else baseStyle
        if (complete) {
            if (start < paced.length) Text(paced.substring(start), style = tail)
        } else if (effective == StreamingAnimation.Fade) {
            FadeStreamingText(paced, messageId, (previous - offset).coerceAtLeast(0), start, tail, motionScale, onTextLayout)
        } else {
            StaticStreamingText(
                paced.substring(start), tail, bar = effective == StreamingAnimation.Typewriter,
                animateCursor = effective != StreamingAnimation.None, onTextLayout = onTextLayout
            )
        }
    }
    if (HtmlSlot !in text) {
        Column(Modifier.streamingHeight().then(modifier)) { segment(text, paced, 0, false) }
        return
    }
    val parts = remember(text) { text.split(HtmlSlot) }
    Column(Modifier.streamingHeight().then(modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var offset = 0
        for ((index, part) in parts.withIndex()) {
            val complete = paced.length > offset + part.length
            val shown = if (complete) part.trim() else part.take(paced.length - offset).trimStart()
            if (shown.isNotEmpty()) key(index) {
                Column(webParagraph()) { segment(if (complete) shown else part.trimStart(), shown, offset, complete) }
            }
            if (!complete) break
            HtmlCodeLine()
            offset += part.length + 1
        }
    }
}

@Composable
private fun rememberPacedText(
    text: String,
    messageId: Int,
    enabled: Boolean,
    motionScale: Int,
    progress: MutableIntState
): String {
    if (!enabled || motionScale <= 0) {
        SideEffect { progress.intValue = text.length }
        return text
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

    return text.substring(0, revealed.coerceIn(0, text.length))
}

@Composable
private fun StaticStreamingText(
    text: String,
    style: TextStyle,
    bar: Boolean,
    animateCursor: Boolean,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val annotated = remember(text, bar) {
        buildAnnotatedString {
            append(text)
            appendInlineContent(CursorId, if (bar) "▏" else "●")
        }
    }
    val inlineContent = rememberStreamCursorContent(bar = bar, animated = animateCursor)
    Text(annotated, style = style, inlineContent = inlineContent, onTextLayout = onTextLayout)
}

@Composable
private fun FadeStreamingText(
    text: String,
    messageId: Int,
    previous: Int,
    startOffset: Int,
    style: TextStyle,
    motionScale: Int,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val durationNanos = (TransitionMillis * motionScale.coerceAtLeast(1)) * 1_000_000L
    var prevLength by remember(messageId) { mutableIntStateOf(previous) }
    val segments = remember(messageId) { mutableStateListOf<FadeSegment>() }
    var frameNanos by remember(messageId) { mutableLongStateOf(0L) }
    var animating by remember(messageId) { mutableStateOf(false) }

    SideEffect {
        if (text.length < prevLength) {
            segments.clear()
            prevLength = text.length
            animating = false
        } else if (text.length > prevLength) {
            segments.add(FadeSegment(prevLength, text.length, -1L))
            prevLength = text.length
            animating = true
        }
    }

    LaunchedEffect(messageId, animating) {
        if (!animating) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                frameNanos = now
                for (i in segments.indices) {
                    if (segments[i].bornNanos < 0L) {
                        segments[i] = segments[i].copy(bornNanos = now)
                    }
                }
                segments.removeAll { now - it.bornNanos >= durationNanos }
                if (segments.isEmpty()) animating = false
            }
            if (!animating) break
        }
    }

    val color = if (style.color != Color.Unspecified) style.color else Ink
    val annotated = buildAnnotatedString {
        val committed = prevLength.coerceIn(startOffset, text.length)
        val firstFade = segments.firstOrNull()?.start?.coerceIn(startOffset, committed) ?: committed
        if (firstFade > startOffset) append(text, startOffset, firstFade)
        var cursor = firstFade
        for (seg in segments) {
            val start = seg.start.coerceIn(cursor, committed)
            val end = seg.end.coerceIn(start, committed)
            if (start > cursor) append(text, cursor, start)
            if (end > start) {
                val raw = if (seg.bornNanos < 0L || frameNanos == 0L) 0f
                else ((frameNanos - seg.bornNanos).toFloat() / durationNanos).coerceIn(0f, 1f)
                val eased = MotionEasing.transform(raw)
                val alpha = 0.28f + 0.72f * eased
                withStyle(SpanStyle(color = color.copy(alpha = color.alpha * alpha))) {
                    append(text, start, end)
                }
            }
            cursor = end
        }
        if (cursor < committed) append(text, cursor, committed)
        if (committed < text.length) {
            withStyle(SpanStyle(color = color.copy(alpha = color.alpha * 0.28f))) {
                append(text, committed, text.length)
            }
        }
        appendInlineContent(CursorId, "●")
    }
    val inlineContent = rememberStreamCursorContent(bar = false, animated = true)
    Text(annotated, style = style, inlineContent = inlineContent, onTextLayout = onTextLayout)
}

@Composable
private fun rememberStreamCursorContent(bar: Boolean, animated: Boolean): Map<String, InlineTextContent> {
    val motionScale = LocalMotionScale.current
    val useAnim = animated && motionScale > 0
    return remember(bar, useAnim, motionScale) {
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
                        Box(Modifier.width(2.dp).height(16.dp).alpha(alpha).background(LocalStyles.current.text(false)))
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
                                .background(LocalStyles.current.text(false), CircleShape)
                        )
                    }
                }
            }
        )
    }
}
