package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.ui.unit.IntSize
import io.github.kineks0_0.luminaweave.data.local.RenderStore
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageEvents
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey
import io.github.kineks0_0.luminaweave.ui.components.BlockTransitions

internal class TavernPageSizes(events: MessageEvents, private val store: RenderStore? = null) {
    private var currentLayout: Layout? = null
    private val chats = mutableMapOf<Int, MutableMap<Int, Reply>>()

    init {
        events.subscribe("host:tavernPageSizes") { chats[it.chatId]?.remove(it.messageId) }
    }

    fun forget(chat: Int) {
        chats.remove(chat)
    }

    fun isCurrent(reply: Reply) = chats[reply.frame.chat]?.get(reply.message) === reply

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
        chat: Int, branch: Int, message: ChatMessage, text: String, layout: Layout, recognized: Boolean = true,
        fromStream: Boolean = false, signature: String? = null
    ): Reply {
        // 识别前还没有脚本配置，临时占位不能清空其他回复的实测尺寸。
        if (recognized && layout != currentLayout) {
            chats.clear()
            currentLayout = layout
        }
        val replies = chats.getOrPut(chat) { mutableMapOf() }
        val frame = WebFrameKey(chat, branch, message.id, message.contentRevision, 0)
        val old = replies[message.id]
        // 预加载可能先拿到同一条回复，保留首个可见页面的流式交接。
        if (layout == currentLayout && old != null && old.text == text && old.frame == frame && (!fromStream || old.fromStream)) return old
        val reply = Reply(message, text, frame, layout, signature, store, fromStream, old?.takeIf { it.frame == frame })
        if (recognized) replies[message.id] = reply else if (old?.text != text || old.frame != frame) replies.remove(message.id)
        return reply
    }

    class Reply(
        private val source: ChatMessage, val text: String, val frame: WebFrameKey,
        layout: Layout, signature: String?, private val store: RenderStore?, val fromStream: Boolean, previous: Reply?
    ) {
        val message get() = source.id
        val profile = layout.profile
        private val prefix = "web1/${frame.branch}/${frame.revision}/$profile/"
        private val input = signature?.let { "$prefix$it/" }

        // 复用网页识别的输入。脚本刷新只替换对应分支、页码的 HTML 和样式。
        private fun panelStage(index: Int) = "panel/${frame.branch}/$index"

        suspend fun panel(index: Int) = input?.let { store?.panel(frame.chat, message, panelStage(index), it) }

        fun savePanel(index: Int, panel: Pair<String, String>?) {
            if (input != null) store?.savePanel(frame.chat, source, panelStage(index), input, panel)
        }

        // 空索引对应整条回复，用于异步识别网页时占位。
        private val sizes = mutableMapOf<Int?, IntSize>()
        // 脚本替换整段内容时沿用旧尺寸占位，不能把它当成新页面的实测结果。
        private var placeholders = previous?.sizes
        private var dirty = false

        init {
            val saved = source.cachedHeight
            if (saved != null && saved.pages.isNotEmpty() && saved.layout.startsWith(input ?: prefix)) {
                val width = saved.layout.substringAfterLast('/').toInt()
                val total = IntSize(width, saved.pixels)
                if (input == null) {
                    // 识别完成前只用整条回复占位，不恢复子页实测值。
                    if (placeholders == null) placeholders = mutableMapOf(null to total)
                } else {
                    sizes[null] = total
                    saved.pages.forEachIndexed { index, height ->
                        if (height > 0) sizes[index] = IntSize(width, height)
                    }
                }
            }
        }

        val transitions = BlockTransitions()

        fun height(index: Int?, width: Int) = sizes[index]?.takeIf { it.width == width }?.height
        fun placeholder(index: Int?, width: Int) = height(index, width)
            ?: placeholders?.get(index)?.takeIf { it.width == width }?.height
        fun measured(index: Int) = index in sizes

        fun record(index: Int?, size: IntSize) {
            val target = if (index == null) IntSize(size.width, transitions.target(size.height)) else size
            if (sizes[index] != target) {
                sizes[index] = target
                dirty = true
            }
            // 子页先测量，整条回复测量结束时合并写入，跳过占位和逐帧动画。
            if (index != null || !dirty || store == null || input == null) return
            val last = sizes.keys.filterNotNull().maxOrNull() ?: return
            val pages = (0..last).map { height(it, size.width) ?: 0 }
            if (pages.all { it == 0 }) return
            store.save(frame.chat, source, "height", input + size.width,
                pages.joinToString(",", prefix = "${target.height},"))
            dirty = false
        }
    }
}
