package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import io.github.kineks0_0.luminaweave.app.plugins.RenderPipeline
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.variableKey
import io.github.kineks0_0.luminaweave.domain.regex.foldStreamingHtml
import io.github.kineks0_0.luminaweave.ui.components.PageInput
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.hasMarkdown
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource

private val standalonePage = Regex("""<(?:!doctype|html|head|body|script|iframe|object|embed)\b""", RegexOption.IGNORE_CASE)
internal fun String.staticPanel() = !standalonePage.containsMatchIn(this)

internal object MessageStats {
    var enabled = false
    var textNanos = 0L
    var blockNanos = 0L
}

// 消息引用只在当前分支保留，跨页面仅复用各阶段的输入和结果。
internal class MessageDisplay(
    private val chat: Conversation, val cache: RenderCache = RenderCache(), live: () -> Boolean = { false }
) {
    private val entries = linkedMapOf<Int, Entry>()
    val pending = mutableSetOf<Int>()
    val pipeline = derivedStateOf { RenderPipeline(chat.renderers, chat.tavernFrontend.takeIf { live() }) }
    data class Prepared(val text: String, val pages: List<TavernPage>) {
        val parts by lazy {
            (0..pages.size).map { i ->
                val start = if (i == 0) 0 else pages[i - 1].range.last + 1
                text.substring(start, pages.getOrNull(i)?.range?.first ?: text.length).trim()
            }
        }
        val markdownParts by lazy { parts.indices.filter { hasMarkdown(parts[it]) } }
    }

    // 显示替换只在当前分支生效。面板独立更新，不改变网页识别和布局缓存的键。
    private val replacements = mutableStateMapOf<String, String>()
    private val panels = mutableStateMapOf<String, List<String?>>()

    fun replace(key: String, text: String?, pages: List<String?>?) {
        if (text == null) replacements.remove(key) else replacements[key] = text
        // 空列表表示脚本已明确撤销面板，不能再用上次的缓存补齐。
        panels[key] = pages.orEmpty()
    }

    fun replacement(message: ChatMessage) = replacements[message.variableKey]
    fun hasDisplay(message: ChatMessage) = message.variableKey in panels
    fun panel(message: ChatMessage, index: Int) = panels[message.variableKey]?.getOrNull(index)

    inner class Entry(val message: ChatMessage, val depth: Int, val streaming: Boolean) {
        val text = derivedStateOf {
            val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
            val preview = streaming && chat.tavernFrontend != null
            val rendered = chat.displayText(message, depth) {
                when {
                    !streaming -> cache.display(it, chat.id, message)
                    preview -> it.preview()
                    else -> it.render()
                }
            }
            val value = if (preview) rendered.foldStreamingHtml() else rendered
            value.also {
                if (start != null) MessageStats.textNanos = start.elapsedNow().inWholeNanoseconds
            }
        }
        val visibleText get() = if (streaming) text.value else replacement(message) ?: text.value

        // 预加载与可见消息共用相同的处理顺序，流式文本继续走原有路径。
        suspend fun prepare(raw: String, frontend: PluginPackage?, source: String): Prepared {
            val nodes = pipeline.value
            val branch = chat.active.id
            val value = nodes.render(RenderPoint.AfterRegex, raw, chat.id, branch, message, cache)
            suspend fun recognize(text: String) = if (frontend == null || '<' !in text || message.fromUser) emptyList() else try {
                pages(frontend, text, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write(source, "网页识别失败：${e.message}", "ERROR")
                emptyList()
            }
            val pages = recognize(value)
            if (pages.isEmpty()) return Prepared(
                nodes.render(RenderPoint.AfterParse, value, chat.id, branch, message, cache), emptyList()
            )
            val originals = if (value == raw) pages else recognize(raw)
            return Prepared(value, pages.mapIndexed { index, page ->
                val unchanged = originals.getOrNull(index)?.html == page.html
                val html = nodes.render(RenderPoint.AfterParse, page.html, chat.id, branch, message, cache, index,
                    deferUpdates = unchanged && nodes.hasIncrementalConsumers && page.helper != null && page.html.staticPanel())
                // 普通插件生成的网页不能继承角色脚本的会话权限。
                if (unchanged && html == page.html) page else page.copy(html = html, helper = null, isolated = true)
            })
        }

        fun cached(frontend: PluginPackage, value: String) = cache.pages[PageInput(frontend, value)]

        suspend fun pages(frontend: PluginPackage, value: String, source: String): List<TavernPage> {
            val key = PageInput(frontend, value)
            return cache.pages.load(key) {
                val start = TimeSource.Monotonic.markNow()
                var fromDisk = false
                val store = cache.store.takeUnless { replacement(message) == value }
                val pages = frontend.tavernPages(value, source, store, chat.id, message) { fromDisk = true }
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
