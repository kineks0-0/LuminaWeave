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
    val language = LocalMessageBlocks.current?.plugin?.language?.takeIf { it in text }
    return remember(cache, chat, message, text, style, density, direction, images, gap, language) {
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
            if (language != null) add(language)
        })
        MessageHeight(cache, chat, message, profile)
    }
}

internal class MessageHeight(
    private val cache: RenderCache, private val chat: Int, private val message: ChatMessage, private val profile: String
) {
    private val key = chat to message.id
    private var saved = cache.heights[key] ?: message.cachedHeight

    val available get() = saved?.layout?.startsWith("$profile/") == true
    fun get(maxWidth: Int) = saved?.takeIf { it.layout == "$profile/$maxWidth" }

    fun record(maxWidth: Int, width: Int, height: Int) {
        if (height <= 0) return
        val value = CachedHeight("$profile/$maxWidth", height, width = width)
        if (value == saved) return
        saved = value
        cache.heights.store(key, value, 0)
        cache.store?.save(chat, message, "height", value.layout, "${width}x$height")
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
