package io.github.kineks0_0.luminaweave.ui.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import io.github.kineks0_0.luminaweave.domain.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.theme.ChatStyles
import io.github.kineks0_0.luminaweave.ui.theme.HeightTransitionMillis
import io.github.kineks0_0.luminaweave.ui.theme.LocalStyles
import io.github.kineks0_0.luminaweave.ui.theme.Spacing
import io.github.kineks0_0.luminaweave.ui.theme.bubbleWidth
import io.github.kineks0_0.luminaweave.ui.theme.wrapReply
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

internal val LocalHeightFrame = staticCompositionLocalOf<() -> Unit> { {} }

internal class MessageViewport(ready: Boolean = true, previous: MessageViewport? = null) {
    var ready by mutableStateOf(ready)
    var animate = true
    var width: Int = previous?.width ?: -1
    var target: Int = previous?.let { it.motion?.pixels ?: it.target } ?: 0
    var motion: HeightMotion? = null

    var coordinates: LayoutCoordinates? = null
    val bubbles = mutableStateMapOf<Any, Rect>()

    suspend fun play(active: HeightMotion, onHeightFrame: () -> Unit) {
        var previous = withFrameNanos { it }
        while (motion === active) withFrameNanos { now ->
            if (motion !== active) return@withFrameNanos
            val before = active.pixels
            if (active.advance(now - previous)) motion = null
            if (active.pixels != before) onHeightFrame()
            previous = now
        }
    }
}

internal class HeightMotion(initial: Int) {
    var pixels by mutableIntStateOf(initial)
        private set
    private var value = initial.toFloat()
    private var velocity = 0f
    private var origin = value
    private var delta = 0f
    private var tangent = 0f
    private var elapsed = 0L
    private var duration = 0L

    fun retarget(target: Int, scale: Float) {
        origin = value
        delta = target - origin
        elapsed = 0L
        val first = duration == 0L
        duration = (HeightTransitionMillis * 1_000_000L * scale).toLong()
        // 首段二次缓出。中途改高时用三次 Hermite 曲线承接速度，反向归零，限制斜率避免越界。
        tangent = if (first) 2 * delta else
            (velocity * duration).coerceIn(minOf(0f, 3 * delta), maxOf(0f, 3 * delta))
    }

    fun advance(nanos: Long): Boolean {
        elapsed += nanos
        val t = (elapsed.toFloat() / duration).coerceAtMost(1f)
        val left = 1f - t
        value = origin + delta * t * t * (3 - 2 * t) + tangent * t * left * left
        velocity = left * (6 * delta * t + tangent * (1 - 3 * t)) / duration
        pixels = value.roundToInt()
        return elapsed >= duration
    }
}

@Composable
internal fun Modifier.replyBubble(viewport: MessageViewport? = null): Modifier {
    val spec = ChatStyles.reply
    val base = bubbleWidth(spec, false)
    if (!spec.enabled) return base
    val background = if (viewport != null) base.bubbleBounds(viewport)
        else base.background(LocalStyles.current.fill(false), RoundedCornerShape(spec.radius.dp))
    return background.padding(horizontal = spec.horizontal.dp, vertical = spec.vertical.dp)
}

internal val WebReplyInset = Spacing.Xs.size

@Composable
internal fun Modifier.webReply(viewport: MessageViewport? = null) =
    if (ChatStyles.wrapReply) replyBubble(viewport) else padding(horizontal = WebReplyInset)

// 每个实际挂载的气泡只提供尺寸。背景在文字模糊层之外绘制，网页之间的独立段落各自保留圆角。
internal fun Modifier.bubbleBounds(viewport: MessageViewport): Modifier = composed {
    val key = remember { Any() }
    DisposableEffect(viewport) { onDispose { viewport.bubbles.remove(key) } }
    onPlaced { child ->
        val parent = viewport.coordinates ?: return@onPlaced
        viewport.bubbles[key] = Rect(parent.localPositionOf(child, Offset.Zero), child.size.toSize())
    }
}

@Composable
private fun Modifier.replyBackground(viewport: MessageViewport): Modifier {
    val colors = LocalStyles.current
    val spec = colors.settings.reply
    if (!spec.enabled) return this
    val fill = colors.fill(false)
    return onPlaced { viewport.coordinates = it }.drawWithContent {
        var bottom = size.height
        for (rect in viewport.bubbles.values) {
            val last = rect.bottom >= viewport.target
            val edge = if (last) size.height else minOf(rect.bottom, size.height)
            if (edge <= rect.top) continue
            val bounds = Size(rect.width, edge - rect.top)
            val radius = minOf(spec.radius.dp.toPx(), bounds.minDimension / 2f)
            drawRoundRect(fill, rect.topLeft, bounds, CornerRadius(radius))
            if (rect.bottom > size.height) bottom = maxOf(rect.top, size.height - spec.vertical.dp.toPx())
        }
        clipRect(bottom = bottom) { this@drawWithContent.drawContent() }
    }
}

// 内容按真实尺寸测量，只有整条消息向列表报告的可见高度参与动画。
@Composable
internal fun Modifier.messageViewport(
    enabled: Boolean = true, viewport: MessageViewport = remember { MessageViewport() }
): Modifier {
    val scope = rememberCoroutineScope()
    val onHeightFrame = LocalHeightFrame.current
    val motionScale = LocalMotionScale.current
    return clipToBounds().replyBackground(viewport).layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        // 等待异步排版时沿用同宽的上一次高度，首次占位不作为过渡起点。
        if (!viewport.ready) {
            val height = if (viewport.width == constraints.maxWidth) viewport.motion?.pixels ?: viewport.target else child.height
            return@layout layout(child.width, constraints.constrainHeight(height)) { child.place(0, 0) }
        }
        val scale = motionScale * (scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f)
        if (!enabled || !viewport.animate || scale <= 0 || viewport.width != constraints.maxWidth) {
            viewport.motion = null
        } else if (child.height != viewport.target) {
            val current = viewport.motion
            val motion = current ?: HeightMotion(viewport.target)
            motion.retarget(child.height, scale)
            if (current == null) {
                viewport.motion = motion
                scope.launch { viewport.play(motion, onHeightFrame) }
            }
        }
        viewport.width = constraints.maxWidth
        viewport.target = child.height
        val shown = constraints.constrainHeight(viewport.motion?.pixels ?: child.height)
        layout(child.width, shown) { child.place(0, 0) }
    }
}

internal data class HeightInput(
    val text: String, val fontSize: TextUnit, val lineHeight: TextUnit, val letterSpacing: TextUnit, val density: Density,
    val direction: LayoutDirection, val images: Boolean, val gap: Int,
    val language: String?, val chat: Int, val branch: Int, val id: Int, val revision: Int
) {
    fun prepare(): HeightProfile {
        val cards = language?.takeIf { it in text }
        val profile = signature(text, buildJsonArray {
            add("height1")
            add(fontSize.toString())
            add(lineHeight.toString())
            add(letterSpacing.toString())
            add(density.density)
            add(density.fontScale)
            add(direction.name)
            add(images)
            add(gap)
            if (cards != null) {
                add(cards)
                add(chat)
                add(branch)
                add(id)
                add(revision)
            }
        })
        return HeightProfile(profile, cards)
    }
}

internal data class HeightProfile(val key: String, val cards: String?)

@Composable
internal fun rememberMessageHeight(
    cache: RenderCache, chat: Int, message: ChatMessage, text: String, style: TextStyle
): MessageHeight {
    val blocks = LocalMessageBlocks.current
    val input = HeightInput(text, style.fontSize, style.lineHeight, style.letterSpacing, LocalDensity.current,
        LocalLayoutDirection.current, LocalMarkdownImages.current, LocalParagraphGap.current, blocks?.plugin?.language,
        chat, blocks?.branchId ?: 0, message.id, message.contentRevision)
    val profile by renderState(cache, input, { cache.profiles.prepared(input) }) {
        cache.profiles.compute(input) { input.prepare() }
    }
    return remember(cache, message, input, profile) {
        MessageHeight(cache, chat, message, profile?.key, profile?.cards)
    }
}

internal class MessageHeight(
    private val cache: RenderCache, private val chat: Int, private val message: ChatMessage, private val profile: String?,
    val cardLanguage: String? = null
) {
    private val key = chat to message.id
    private var saved = cache.heights.prepared(key) ?: message.cachedHeight
    val cardLayout = profile.takeIf { cardLanguage != null }
    private var cards = emptyMap<Int, CardSize>()
    private var cardWidth = 0
    private val emptyCards = if (cardLanguage != null) mutableSetOf<Int>() else null

    val preparing get() = profile == null
    val available get() = if (preparing) saved?.width != null
        else saved?.layout?.startsWith("$profile/") == true
    // 签名就绪前只用于整条消息占位，不能用来恢复卡片或写回。
    fun placeholder(width: Int) = if (preparing) saved?.takeIf { it.width != null && it.layout.endsWith("/$width") }
        else get(width)
    fun get(maxWidth: Int) = saved?.takeIf { it.layout == "$profile/$maxWidth" }

    fun cardSize(maxWidth: Int, offset: Int) =
        if (maxWidth == cardWidth) cards[offset] else get(maxWidth)?.cards?.get(offset)

    fun card(maxWidth: Int, offset: Int, measured: CardSize, spacing: Int): CardSize {
        if (cardWidth != maxWidth) {
            cardWidth = maxWidth
            emptyCards?.clear()
            cards = get(maxWidth)?.cards.orEmpty()
        }
        // 卡片首帧可能只有 Markdown 的段间距，先沿用上次实测尺寸。
        if (measured.height <= spacing) return cards[offset] ?: measured.also { emptyCards?.add(offset) }
        emptyCards?.remove(offset)
        if (cards[offset] != measured) cards = cards + (offset to measured)
        return measured
    }

    private var pending by mutableIntStateOf(0)
    val provisional get() = preparing || pending > 0 || !emptyCards.isNullOrEmpty()

    @Composable
    fun pendingSize() {
        DisposableEffect(this) {
            pending++
            onDispose { pending-- }
        }
    }

    fun record(maxWidth: Int, width: Int, height: Int) {
        if (provisional || height <= 0) return
        val sizes = if (cardWidth == maxWidth) cards else get(maxWidth)?.cards.orEmpty()
        val value = CachedHeight("$profile/$maxWidth", height, width = width, cards = sizes)
        if (value == saved) return
        saved = value
        cache.recordHeight(chat, message, value)
    }
}

// 用气泡内的可用宽度校验缓存，加载时按正文实测宽高占位。
internal fun Modifier.messageHeight(size: MessageHeight?, ready: Boolean, estimates: Set<Int> = emptySet()): Modifier {
    if (size == null) return this
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        if (ready && estimates.isEmpty()) size.record(constraints.maxWidth, child.width, child.height)
        val cached = if (ready) null else size.placeholder(constraints.maxWidth)
        val width = constraints.constrainWidth(cached?.width ?: child.width)
        val height = constraints.constrainHeight(cached?.pixels ?: child.height)
        layout(width, height) { child.place(0, 0) }
    }
}
