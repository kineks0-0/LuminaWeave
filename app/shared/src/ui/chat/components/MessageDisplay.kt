package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.derivedStateOf
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.ui.components.PageInput
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import kotlin.time.TimeSource

internal object MessageStats {
    var enabled = false
    var textNanos = 0L
    var blockNanos = 0L
}

// 消息引用只在当前分支保留，跨页面仅复用各阶段的输入和结果。
internal class MessageDisplay(private val chat: Conversation, val cache: RenderCache = RenderCache()) {
    private val entries = linkedMapOf<Int, Entry>()
    val pending = mutableSetOf<Int>()

    inner class Entry(val message: ChatMessage, val depth: Int, val streaming: Boolean) {
        val text = derivedStateOf {
            val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
            val value = if (streaming) chat.displayText(message, depth) else chat.displayText(message, depth) {
                cache.display(it, chat.id, message)
            }
            value.also {
                if (start != null) MessageStats.textNanos = start.elapsedNow().inWholeNanoseconds
            }
        }
        fun cached(frontend: PluginPackage, value: String) = cache.pages[PageInput(frontend, value)]

        suspend fun pages(frontend: PluginPackage, value: String, source: String): List<TavernPage> {
            val key = PageInput(frontend, value)
            return cache.pages.load(key) {
                val start = TimeSource.Monotonic.markNow()
                var fromDisk = false
                val pages = frontend.tavernPages(value, source, cache.store, chat.id, message) { fromDisk = true }
                cache.pages.store(key, pages, start.elapsedNow().inWholeNanoseconds, fromDisk)
                pages
            }
        }
    }

    fun entry(message: ChatMessage, depth: Int, streaming: Boolean = false): Entry {
        val old = entries.remove(message.id)
        val entry = if (old?.message == message && old.depth == depth && old.streaming == streaming) old
            else Entry(message, depth, streaming)
        entries[message.id] = entry
        if (entries.size > 64) entries.remove(entries.keys.first())
        return entry
    }
}
