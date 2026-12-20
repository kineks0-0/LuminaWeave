package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.constrainHeight
import io.github.kineks0_0.luminaweave.data.local.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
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
    return remember(cache, chat, message, text, style, density, direction, images, gap) {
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
    fun get(width: Int) = saved?.takeIf { it.layout == "$profile/$width" }?.pixels

    fun record(width: Int, height: Int) {
        if (height <= 0 || height == get(width)) return
        val value = CachedHeight("$profile/$width", height)
        saved = value
        cache.heights.store(key, value, 0)
        cache.store?.save(chat, message, "height", value.layout, height.toString())
    }
}

// 在气泡内测量，宽度已扣除内边距。仅加载中使用旧值，正文始终按实际内容排版。
internal fun Modifier.messageHeight(size: MessageHeight?, ready: Boolean): Modifier {
    if (size == null) return this
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val width = constraints.maxWidth
        if (ready) size.record(width, child.height)
        val height = if (ready) child.height else size.get(width) ?: child.height
        layout(child.width, constraints.constrainHeight(height)) { child.place(0, 0) }
    }
}
