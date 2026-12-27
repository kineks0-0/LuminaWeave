package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.ui.unit.IntSize
import io.github.kineks0_0.luminaweave.data.local.RenderStore
import io.github.kineks0_0.luminaweave.data.local.signature
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageEvents
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey

internal class TavernPageSizes(events: MessageEvents, private val store: RenderStore? = null) {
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
        val restrictNetwork: Boolean = false, val helper: Boolean = true, val replyLayout: String = "",
        val scriptPanel: String? = null
    ) {
        // 开启角色脚本后，原始 HTML 相同也不能复用替换前的尺寸和快照。
        val profile get() = "${frontend.version}/$limits/$density/$fontScale/$restrictNetwork/$helper/${dependencies.joinToString()}$replyLayout" +
            (scriptPanel?.let { "/panel/$it" } ?: "")
    }

    // 正则和剧情变量都能改变显示文本，正文版本相同也可能需要重新测量。
    fun reply(
        chat: Int, branch: Int, message: ChatMessage, text: String, layout: Layout, recognized: Boolean = true
    ): Reply {
        if (layout != currentLayout) {
            chats.clear()
            currentLayout = layout
        }
        val replies = chats.getOrPut(chat) { mutableMapOf() }
        val frame = WebFrameKey(chat, branch, message.id, message.contentRevision, 0)
        val old = replies[message.id]
        if (old != null && old.text == text && old.frame == frame) return old
        val reply = Reply(message, text, frame, layout, store)
        if (recognized) replies[message.id] = reply else replies.remove(message.id)
        return reply
    }

    class Reply(
        private val source: ChatMessage, val text: String, val frame: WebFrameKey,
        layout: Layout, private val store: RenderStore?
    ) {
        val message get() = source.id
        val profile = layout.profile
        private val input by lazy {
            "web1/${frame.branch}/${frame.revision}/$profile/${layout.frontend.signature(text)}/"
        }

        // 复用网页识别的输入。脚本刷新只替换对应分支、页码的 HTML 和样式。
        private fun panelStage(index: Int) = "panel/${frame.branch}/$index"

        suspend fun panel(index: Int) = store?.panel(frame.chat, message, panelStage(index), input)

        fun savePanel(index: Int, panel: Pair<String, String>?) {
            store?.savePanel(frame.chat, source, panelStage(index), input, panel)
        }

        // 空索引对应整条回复，用于异步识别网页时占位。
        private val sizes = mutableMapOf<Int?, IntSize>()
        private var dirty = false

        init {
            val saved = source.cachedHeight
            if (saved != null && saved.pages.isNotEmpty() && saved.layout.startsWith(input)) {
                val width = saved.layout.substringAfterLast('/').toInt()
                sizes[null] = IntSize(width, saved.pixels)
                saved.pages.forEachIndexed { index, height ->
                    if (height > 0) sizes[index] = IntSize(width, height)
                }
            }
        }

        // 整条回复按各网页的最终高度占位，切走时不保留动画中间值。
        private val remaining = mutableMapOf<Int, Int>()

        fun transition(index: Int, delta: Int) {
            if (delta == 0) remaining.remove(index) else remaining[index] = delta
        }

        fun height(index: Int?, width: Int) = sizes[index]?.takeIf { it.width == width }?.height

        fun record(index: Int?, size: IntSize) {
            val target = if (index == null && remaining.isNotEmpty()) {
                IntSize(size.width, size.height + remaining.values.sum())
            } else size
            if (sizes[index] != target) {
                sizes[index] = target
                dirty = true
            }
            // 子页先测量，整条回复测量结束时合并写入，跳过占位和逐帧动画。
            if (index != null || !dirty || store == null) return
            val last = sizes.keys.filterNotNull().maxOrNull() ?: return
            val pages = (0..last).map { height(it, size.width) ?: 0 }
            if (pages.all { it == 0 }) return
            store.save(frame.chat, source, "height", input + size.width,
                pages.joinToString(",", prefix = "${target.height},"))
            dirty = false
        }
    }
}
