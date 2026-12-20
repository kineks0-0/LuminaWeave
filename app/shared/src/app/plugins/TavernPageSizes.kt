package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.ui.unit.IntSize
import io.github.kineks0_0.luminaweave.domain.chat.MessageEvents
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey

internal class TavernPageSizes(events: MessageEvents, private val frames: WebFrames? = null) {
    private var currentLayout: Layout? = null
    private val chats = mutableMapOf<Int, MutableMap<Int, Reply>>()

    init {
        events.subscribe("host:tavernPageSizes") { chats[it.chatId]?.remove(it.messageId) }
    }

    fun forget(chat: Int) {
        chats.remove(chat)
    }

    data class Layout(
        val frontend: PluginPackage, val limits: IntRange, val density: Float, val fontScale: Float,
        val dependencies: Set<WebDependency> = WebDependency.entries.toSet(),
        val restrictNetwork: Boolean = false, val helper: Boolean = true, val replyLayout: String = ""
    ) {
        val profile get() = "${frontend.version}/$limits/$density/$fontScale/$restrictNetwork/$helper/${dependencies.joinToString()}$replyLayout"
    }

    // 正则和剧情变量都能改变显示文本，正文版本相同也可能需要重新测量。
    fun reply(
        chat: Int, message: Int, text: String, layout: Layout, recognized: Boolean = true,
        frame: WebFrameKey? = null
    ): Reply {
        if (layout != currentLayout) {
            chats.clear()
            currentLayout = layout
        }
        val replies = chats.getOrPut(chat) { mutableMapOf() }
        val old = replies[message]
        if (old != null && old.text == text && old.frame == frame) return old
        // 含有 < 的普通文本也会进入识别流程，仅为确认包含网页的回复保留记录。
        val reply = Reply(message, text, frame, if (frame == null) "" else layout.profile)
        if (frame != null && frames != null) {
            for ((key, saved) in frames.sizes) {
                if (key.chat != chat || key.message != message || key.branch != frame.branch ||
                    key.revision != frame.revision || saved.layout != reply.profile) continue
                reply.record(key.index, IntSize(saved.width, saved.height))
                if (saved.replyHeight > 0) reply.record(null, IntSize(saved.width, saved.replyHeight))
            }
        }
        if (recognized) replies[message] = reply else replies.remove(message)
        return reply
    }

    class Reply(val message: Int, val text: String, val frame: WebFrameKey?, val profile: String) {
        // 空索引对应整条回复，用于异步识别网页时占位。
        private val sizes = mutableMapOf<Int?, IntSize>()

        // 整条回复按各网页的最终高度占位，切走时不保留动画中间值。
        private val remaining = mutableMapOf<Int, Int>()

        fun transition(index: Int, delta: Int) {
            if (delta == 0) remaining.remove(index) else remaining[index] = delta
        }

        fun height(index: Int?, width: Int) = sizes[index]?.takeIf { it.width == width }?.height

        fun record(index: Int?, size: IntSize) {
            sizes[index] = if (index == null && remaining.isNotEmpty()) {
                IntSize(size.width, size.height + remaining.values.sum())
            } else size
        }
    }
}
