package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import io.github.kineks0_0.luminaweave.domain.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import io.github.kineks0_0.luminaweave.ui.theme.TransitionMillis
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

// 各块独立展开或收起，整条消息始终缓存最终高度。
internal class BlockTransitions {
    private val remaining = mutableMapOf<Any, Int>()

    fun update(block: Any, delta: Int) {
        if (delta == 0) remaining.remove(block) else remaining[block] = delta
    }

    fun target(height: Int) = if (remaining.isEmpty()) height else height + remaining.values.sum()
}

private class BlockHeight {
    var width = -1
    var target = 0
    var animation: Animatable<Int, AnimationVector1D>? = null
}

// 首次测量不启动动画。后续只在布局阶段读取过渡高度，子树仍按实际尺寸排版。
@Composable
internal fun Modifier.blockTransition(transitions: BlockTransitions? = null, enabled: Boolean = true): Modifier {
    val block = remember { BlockHeight() }
    if (transitions != null) DisposableEffect(transitions) { onDispose { transitions.update(block, 0) } }
    val scope = rememberCoroutineScope()
    val motion = motionTween<Int>(TransitionMillis)
    return clipToBounds().layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val target = child.height
        if (!enabled || motion.durationMillis <= 0 || block.width != constraints.maxWidth) {
            block.animation = null
        } else if (target != block.target) {
            val animation = block.animation ?: Animatable(block.target, Int.VectorConverter).also { block.animation = it }
            scope.launch { animation.animateTo(target, motion) }
        }
        block.width = constraints.maxWidth
        block.target = target
        val shown = constraints.constrainHeight(block.animation?.value ?: target)
        transitions?.update(block, target - shown)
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
    val transitions = BlockTransitions()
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

    fun record(maxWidth: Int, width: Int, measured: Int) {
        if (provisional) return
        val height = transitions.target(measured)
        if (height <= 0) return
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
