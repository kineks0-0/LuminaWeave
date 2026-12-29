package io.github.kineks0_0.luminaweave.ui.chat.components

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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.components.MessageViewport
import io.github.kineks0_0.luminaweave.ui.components.StreamingMarkdown
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

internal val LocalStreamingAnimation = staticCompositionLocalOf { StreamingAnimation.Blur }
internal val LocalSmoothStreaming = staticCompositionLocalOf { false }
internal val LocalStreamingFollow = compositionLocalOf { StreamingFollow.Height }

private const val CursorId = "stream_cursor"
private const val StreamBlockSize = 768

private data class FadeSegment(val start: Int, val end: Int, val bornNanos: Long = -1L, val layerStart: Long = -1L)

@Composable
internal fun animateStreamHeight() = LocalMotionScale.current > 0 && (
    LocalStreamingFollow.current == StreamingFollow.Height ||
        LocalSmoothStreaming.current && LocalStreamingAnimation.current != StreamingAnimation.None
)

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
    transition: ReplyTransition? = null,
    viewport: MessageViewport? = null,
    reasoning: Boolean = false,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    StreamingReplyText(
        if (reasoning) remember(text) { MessageDisplay.Prepared(text) } else key(messageId) { rememberStreamContent(text) },
        remember(messageId, progress) { ReplyPlayback(progress) },
        messageId, modifier, transition, viewport, reasoning, onTextLayout
    )
}

@Composable
internal fun StreamingReplyText(
    content: MessageDisplay.Prepared,
    playback: ReplyPlayback,
    messageId: Int,
    modifier: Modifier,
    transition: ReplyTransition?,
    viewport: MessageViewport?,
    reasoning: Boolean = false,
    onTextLayout: (TextLayoutResult) -> Unit
) {
    val anim = LocalStreamingAnimation.current
    val smooth = LocalSmoothStreaming.current
    val motionScale = LocalMotionScale.current
    val baseStyle = LocalTextStyle.current.merge(
        if (reasoning) SummaryTextStyle.copy(color = Muted) else LocalStyles.current.message(false)
    )
    val progress = playback.progress
    val change = playback.change(content)
    val revision = playback.revision + if (change != null) 1 else 0
    val lines = if (smooth && motionScale > 0) {
        val measurer = rememberTextMeasurer(cacheSize = 0)
        remember(messageId, baseStyle, measurer, motionScale, revision) {
            StreamLines(baseStyle, measurer, motionScale, change?.visible ?: progress.intValue)
        }
    } else null
    val visible = rememberPacedLength(content.pacedText, lines, progress, change?.visible)
    val effective = if (motionScale <= 0) StreamingAnimation.None else anim
    SideEffect { playback.display(content, visible, change, transition) }

    @Composable fun segment(part: MessagePart, end: Int, complete: Boolean) {
        val source = part.text
        val offset = part.start
        val document = part.document
        val first = minOf(end, part.plainStart)
        if (document != null) {
            val previous = change?.visible ?: playback.previous
            StreamingMarkdown(document, source, baseStyle, offset, first, previous - offset, revision, transition)
        }
        val gap = if (reasoning) 0 else LocalParagraphGap.current
        val blocks = remember(messageId, gap) { StreamBlocks(StreamBlockSize, gap > 0) }
        blocks.update(source, first, end)
        val start = blocks.tail
        if (blocks.complete.isNotEmpty()) {
            CompletedStreamBlocks(blocks.complete, baseStyle, gap, blocks.trailingGap, transition, offset + first)
        }
        val tail = if (gap > 0 && start != first) baseStyle.blockStyle(false, true) else baseStyle
        if (complete) {
            if (start < end) Text(remember(source, start, end) { source.substring(start, end) }, style = tail)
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
        val region = if (document == null || start < end) transition?.region(offset + start) else null
        val measured: (TextLayoutResult) -> Unit = {
            region?.layout = it
            lines?.update(it, offset + start)
            onTextLayout(it)
        }
        Box(region?.modifier ?: Modifier) {
            if (effective == StreamingAnimation.Fade || effective == StreamingAnimation.Blur) {
                key(revision) {
                    val previous = remember(messageId) { change?.visible ?: progress.intValue }
                    FadeStreamingText(content, messageId, (previous - offset).coerceAtLeast(0), start, end,
                        tail, motionScale, effective == StreamingAnimation.Blur, measured)
                }
            } else {
                val cursor = rememberStreamCursorContent(bar, effective != StreamingAnimation.None, tail.color)
                BasicText(content, style = tail, inlineContent = cursor, onTextLayout = measured)
            }
        }
    }
    val parts = content.parts
    // 首帧可能只有光标或 HTML 占位符，按正文可用宽度判断换行。
    val bodyModifier = if (lines == null) modifier else modifier.layout { measurable, constraints ->
        lines.width = constraints.maxWidth
        val child = measurable.measure(constraints)
        layout(child.width, child.height) { child.place(0, 0) }
    }
    // 首次识别网页时，前文仍在原来的组合位置，保留解析状态和渐显进度。
    val web = parts.size > 1
    Column(bodyModifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((index, part) in parts.withIndex()) {
            val end = (visible - part.start).coerceAtMost(part.text.length)
            val complete = part.page != null && visible > part.page
            if (!web || end > 0) key(index) {
                CompositionLocalProvider(LocalMessageSegment provides index) {
                    Column(if (web) webParagraph(viewport) else Modifier) { segment(part, end, complete) }
                }
            }
            if (!complete) break
            HtmlCodeLine(transition?.region(part.page)?.modifier ?: Modifier)
        }
    }
}

@Composable
private fun CompletedStreamBlocks(
    blocks: List<String>, style: TextStyle, gap: Int, trailingGap: Boolean, transition: ReplyTransition?, start: Int
) {
    var offset = start
    for ((index, block) in blocks.withIndex()) {
        val region = transition?.region(offset)
        Text(block, region?.modifier ?: Modifier, style = if (gap > 0) style.blockStyle(index == 0, false) else style,
            onTextLayout = if (region == null) null else { layout -> region.layout = layout })
        offset += block.length + 1
        if (gap > 0 && (blocks.getOrNull(index + 1)?.startsWith('\n') ?: trailingGap)) {
            Spacer(Modifier.height(gap.dp))
        }
    }
}

private class StreamLines(
    private val style: TextStyle,
    private val measurer: TextMeasurer,
    motionScale: Int,
    private var received: Int
) {
    private val millis = motionScale * 1_000_000L
    private val arrivals = ArrayDeque<Pair<Long, Int>>()
    private var nextLine = 0L
    private var lastFrame = 0L
    private var speed = 28f
    // 新回复和局部改写后，下一帧就可以出第一个字，之后再按帧间隔累积。
    private var carry = 1f
    var width = 0
    private var lineStart = 0

    fun update(layout: TextLayoutResult, offset: Int) {
        // 光标可能独占下一行，按最后一个正文字符确定需要重排的起点。
        val last = (layout.layoutInput.text.length - 2).coerceAtLeast(0)
        lineStart = offset + layout.getLineStart(layout.getLineForOffset(last))
    }

    private fun measure(text: String, start: Int): TextLayoutResult {
        val end = minOf(text.length, start + StreamBlockSize)
        return measurer.measure(text.substring(start, end), style,
            constraints = Constraints(maxWidth = width))
    }

    // 积压很多行时从第一行就加速，让首行尽快可读。
    private fun lineDelay(lines: Int) = minOf(PressMillis, 500 / lines) * millis

    // 同一时间窗内的小分片合并判断。积压消化完后，下次输入重新判断。
    fun advance(text: String, visible: Int, now: Long): Int {
        val elapsed = if (lastFrame == 0L) 0f else (now - lastFrame).toFloat() / millis
        lastFrame = now
        if (text.length < received || elapsed > 500f) {
            arrivals.clear()
            received = visible
            nextLine = 0L
            speed = 28f
            carry = 1f
        }
        while (arrivals.isNotEmpty() && now - arrivals.first().first >= 500 * millis) arrivals.removeFirst()
        val idle = visible == received
        if (text.length > received) {
            arrivals.addLast(now to received)
            received = text.length
            val start = arrivals.first { now - it.first < FeedbackMillis * millis }.second
            if (nextLine == 0L && received - start > 1) {
                val recent = measure(text, start)
                if (recent.lineCount > 1) nextLine = now + lineDelay(recent.lineCount)
            }
        }
        // 用最近半秒的到达量估计每秒速率，按帧间隔平滑变速，分片之间保留余量。
        val rate = (received - (arrivals.firstOrNull()?.second ?: received)) * 2f
        val desired = maxOf(28f, rate, (received - visible) / .22f)
        val dt = if (idle) 0f else elapsed.coerceAtMost(50f)
        speed += (desired - speed) * (1f - exp(-dt / 100f))
        if (nextLine == 0L) {
            carry += speed * dt / 1000f
            val step = carry.roundToInt()
            if (step == 0) return visible
            carry -= step
            val end = (visible + step).coerceAtMost(received)
            return if (end < received && text[end - 1].isHighSurrogate()) end + 1 else end
        }
        if (now < nextLine) return visible

        val start = if (visible - lineStart in 0 until StreamBlockSize) lineStart else visible
        val layout = measure(text, start)
        val line = layout.getLineForOffset(visible - start)
        // 取下一行起点，连同行尾的换行符一起显示。
        val end = start + if (line + 1 < layout.lineCount) layout.getLineStart(line + 1) else layout.layoutInput.text.length
        nextLine = if (end == text.length) 0L else maxOf(now, nextLine + lineDelay(layout.lineCount - line))
        return end
    }
}

@Composable
private fun rememberPacedLength(
    text: String,
    lines: StreamLines?,
    progress: MutableIntState,
    adjusted: Int?
): Int {
    if (lines == null) {
        SideEffect { progress.intValue = text.length }
        return text.length
    }
    var revealed by progress
    val latestText by rememberUpdatedState(text)

    LaunchedEffect(lines) {
        snapshotFlow { latestText }.collect {
            if (revealed > latestText.length) revealed = latestText.length
            while (revealed < latestText.length) {
                withFrameNanos { now ->
                    val target = latestText
                    if (revealed >= target.length) revealed = target.length
                    else if (lines.width > 0) revealed = lines.advance(target, revealed, now)
                }
            }
        }
    }

    val position = revealed
    val end = (adjusted ?: position).coerceIn(0, text.length)
    val safe = if (end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
    if (adjusted != null) SideEffect { revealed = safe }
    return safe
}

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
