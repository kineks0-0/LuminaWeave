package io.github.kineks0_0.luminaweave.ui.chat.components.message

import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay.Prepared
import io.github.kineks0_0.luminaweave.ui.render.animation.ReplyTransition
import io.github.kineks0_0.luminaweave.ui.theme.TransitionMillis
import kotlin.random.Random
import kotlinx.coroutines.delay

internal class ReplyReplay(val message: ChatMessage, private val source: String) {
    // 中途停止回放时直接恢复原消息。
    val playback = ReplyPlayback(playToEnd = false)
    var text by mutableStateOf("")
        private set

    suspend fun play() {
        var end = 0
        while (end < source.length) {
            end = (end + Random.nextInt(1, 8)).coerceAtMost(source.length)
            if (end < source.length && source[end - 1].isHighSurrogate()) end++
            text = source.take(end)
            delay(Random.nextLong(35, 145))
        }
        delay(TransitionMillis.toLong())
        playback.playToEnd = true
    }
}

// start..oldEnd 是旧画面要交接的区间，visible 之后的文字仍按流式节奏出现。
internal data class ReplyChange(val start: Int, val oldEnd: Int, val visible: Int)

// 没有原文位置的预览和回放，取能在新版本中找到的最长旧后缀作为保留段。
private fun String.retainedEnd(old: String, start: Int): Int {
    var low = 0
    var high = minOf(length, old.length) - start
    var end = minOf(length, old.length)
    while (low < high) {
        val count = (low + high + 1) / 2
        val at = indexOf(old.takeLast(count), start)
        if (at < 0) high = count - 1 else {
            low = count
            end = at + count
        }
    }
    return end
}

internal fun Prepared.changeFrom(old: Prepared, visible: Int): ReplyChange? {
    if (visible == 0 || text.regionMatches(0, old.text, 0, visible)) return null
    var start = 0
    while (start < visible && start < text.length && text[start] == old.text[start]) start++
    val source = old.offsets?.source ?: old.text
    val mapped = offsets?.takeIf { it.source.startsWith(source) }?.position(source.length)
    var end = mapped ?: text.retainedEnd(old.text.take(visible), start)
    var oldEnd = if (mapped == null) visible else old.text.length
    while (oldEnd > start && end > start && old.text[oldEnd - 1] == text[end - 1]) {
        oldEnd--
        end--
    }
    val shown = if (visible >= oldEnd) visible - oldEnd + end else minOf(visible, end)
    return ReplyChange(start, minOf(visible, oldEnd), shown)
}

// 只在画面提交后推进基准。后台跳过的版本不会成为下一次动画的起点。
internal class ReplyPlayback(val progress: MutableIntState = mutableIntStateOf(0), var playToEnd: Boolean = true) {
    val pendingReveals = mutableIntStateOf(0)
    private var displayedSource by mutableStateOf<String?>(null)

    fun hasPendingText(source: String) = displayedSource != source

    fun hasPendingReveal(source: String) = playToEnd && (hasPendingText(source) || pendingReveals.intValue > 0)

    var current: Prepared? = null
        private set
    var visible = 0
        private set
    var revision = 0
        private set

    val previous get() = if (current == null) progress.intValue else visible

    fun change(next: Prepared) = current?.takeUnless { it === next }?.let { next.changeFrom(it, visible) }

    private fun ReplyTransition.update(next: Prepared, change: ReplyChange?) {
        val old = current ?: return
        if (old === next || visible == 0) return
        if (change != null) {
            replace(change.start, change.oldEnd, visible, change.oldEnd + change.visible - visible)
            return
        }
        val index = next.parts.indexOfLast { it.start < visible }
        val part = next.parts.getOrNull(index) ?: return
        val previous = old.parts.getOrNull(index)?.document
        val range = part.document?.recognized(previous, visible - part.start) ?: return
        replace(part.start + range.first, part.start + range.last + 1, visible)
    }

    fun display(next: Prepared, end: Int, change: ReplyChange?, transition: ReplyTransition?) {
        if (change != null) revision++
        transition?.update(next, change)
        current = next
        visible = end
        // 末包和结束信号可能同帧到达，按已上屏的原文判断解析和出字是否都已追上。
        displayedSource = if (end == next.text.length) next.offsets?.source ?: next.text else null
    }

    fun finish(next: Prepared, transition: ReplyTransition?) {
        val old = current
        if (old === next) return
        if (old != null && transition != null && visible > 0) {
            val slot = if (old.pages.isEmpty() && next.pages.isNotEmpty()) old.parts.first().page ?: -1 else -1
            val page = old.pages.firstOrNull { it !in next.pages }
            when {
                slot in 0 until visible -> transition.replace(slot, slot + 1, visible)
                page != null -> transition.replace(page.range.first, page.range.last + 1, visible)
                else -> transition.update(next, change(next))
            }
        }
        current = next
        visible = next.text.length
        displayedSource = null
    }
}
