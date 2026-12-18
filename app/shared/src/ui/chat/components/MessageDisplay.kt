package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.derivedStateOf
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import kotlin.time.TimeSource

internal object MessageStats {
    var enabled = false
    var textNanos = 0L
    var blockNanos = 0L
    var sizeHits = 0
}

// 生命周期跟随分支，列表项离屏后仍能复用正则结果和网页识别结果。
internal class MessageDisplay(private val chat: Conversation) {
    private val entries = linkedMapOf<Int, Entry>()
    val pending = mutableSetOf<Int>()

    inner class Entry(val message: ChatMessage, val depth: Int) {
        val text = derivedStateOf {
            val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
            chat.displayText(message, depth).also {
                if (start != null) MessageStats.textNanos = start.elapsedNow().inWholeNanoseconds
            }
        }
        var layout: MessageLayout? = null
        private var plugin: PluginPackage? = null
        private var input: String? = null
        private var result: List<TavernPage>? = null

        fun cached(frontend: PluginPackage, value: String) =
            if (plugin === frontend && input == value) result else null

        suspend fun pages(frontend: PluginPackage, value: String, source: String): List<TavernPage> =
            cached(frontend, value) ?: frontend.tavernPages(value, source).also {
                plugin = frontend
                input = value
                result = it
            }
    }

    fun entry(message: ChatMessage, depth: Int): Entry {
        val old = entries.remove(message.id)
        val entry = if (old?.message == message && old.depth == depth) old else Entry(message, depth)
        entries[message.id] = entry
        if (entries.size > 64) entries.remove(entries.keys.first())
        return entry
    }
}
