package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import io.github.kineks0_0.luminaweave.domain.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

@Composable
internal fun rememberMessageHeight(
    cache: RenderCache, chat: Int, message: ChatMessage, text: String, style: TextStyle
): MessageHeight {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val images = LocalMarkdownImages.current
    val gap = LocalParagraphGap.current
    val blocks = LocalMessageBlocks.current?.takeIf { it.plugin.language in text }
    return remember(cache, chat, message, text, style, density, direction, images, gap, blocks) {
        val profile = signature(text, buildJsonArray {
            add("height1")
            add(style.fontSize.toString())
            add(style.lineHeight.toString())
            add(style.letterSpacing.toString())
            add(density.density)
            add(density.fontScale)
            add(direction.name)
            add(images)
            add(gap)
            if (blocks != null) {
                add(blocks.plugin.language)
                add(chat)
                add(blocks.branchId)
                add(message.id)
                add(message.contentRevision)
            }
        })
        MessageHeight(cache, chat, message, profile, blocks?.plugin?.language)
    }
}

internal class MessageHeight(
    private val cache: RenderCache, private val chat: Int, private val message: ChatMessage, private val profile: String,
    val cardLanguage: String? = null
) {
    private val key = chat to message.id
    private var saved = cache.heights[key] ?: message.cachedHeight
    val cardLayout = profile.takeIf { cardLanguage != null }
    private var cards = emptyMap<Int, CardSize>()
    private var cardWidth = 0

    val available get() = saved?.layout?.startsWith("$profile/") == true
    fun get(maxWidth: Int) = saved?.takeIf { it.layout == "$profile/$maxWidth" }

    fun card(maxWidth: Int, offset: Int, measured: CardSize, spacing: Int): CardSize {
        if (cardWidth != maxWidth) {
            cardWidth = maxWidth
            cards = get(maxWidth)?.cards.orEmpty()
        }
        // 卡片首帧可能只有 Markdown 的段间距，先沿用上次实测尺寸。
        if (measured.height <= spacing) return cards[offset] ?: measured
        if (cards[offset] != measured) cards = cards + (offset to measured)
        return measured
    }

    fun record(maxWidth: Int, width: Int, height: Int) {
        if (height <= 0) return
        val sizes = if (cardWidth == maxWidth) cards else get(maxWidth)?.cards.orEmpty()
        val value = CachedHeight("$profile/$maxWidth", height, width = width, cards = sizes)
        if (value == saved) return
        saved = value
        cache.heights.store(key, value, 0)
        cache.store?.save(chat, message, "height", value.layout, buildString {
            append("${width}x$height")
            for ((offset, size) in sizes) append(";$offset:${size.width}x${size.height}")
        })
    }
}

// 用气泡内的可用宽度校验缓存，加载时按正文实测宽高占位。
internal fun Modifier.messageHeight(size: MessageHeight?, ready: Boolean): Modifier {
    if (size == null) return this
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        if (ready) size.record(constraints.maxWidth, child.width, child.height)
        val cached = if (ready) null else size.get(constraints.maxWidth)
        val width = constraints.constrainWidth(cached?.width ?: child.width)
        val height = constraints.constrainHeight(cached?.pixels ?: child.height)
        layout(width, height) { child.place(0, 0) }
    }
}
