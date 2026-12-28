package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import io.github.kineks0_0.luminaweave.app.plugins.ImageTags
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.RenderPipeline
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.data.local.preloadTavernHistory
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.variableKey
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.foldStreamingHtml
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import io.github.kineks0_0.luminaweave.ui.components.PageInput
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.hasMarkdown
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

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

    suspend fun prepareStory() {
        val path = chat.storyPath
        withContext(Dispatchers.Default) { preloadTavernHistory(path) }
    }

    // 摘要有效性校验可能读取当前分页窗口外的原文。
    val history = snapshotFlow {
        if (chat.active.summaries.isEmpty()) null else chat.memory.history()
    }.flowOn(Dispatchers.Default)

    data class Request(
        val input: DisplayInput, val replacement: String?, val hideTags: Boolean,
        val frontend: PluginPackage?, val pipeline: RenderPipeline?
    )

    val pipeline = derivedStateOf { RenderPipeline(chat.renderers, chat.tavernFrontend.takeIf { live() }) }
    data class Prepared(val text: String, val pages: List<TavernPage>, val markdown: Boolean = false) {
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
        val input = derivedStateOf { chat.displayInput(message, depth) }
        val preview get() = streaming && chat.tavernFrontend != null

        suspend fun text(): String {
            message.page?.preload()
            return text(input.value)
        }

        suspend fun text(input: DisplayInput, preview: Boolean = this.preview): String {
            val start = if (MessageStats.enabled) TimeSource.Monotonic.markNow() else null
            val value = when {
                preview -> withContext(Dispatchers.Default) { input.preview().foldStreamingHtml() }
                input.rules.isEmpty() -> input.text
                streaming -> withContext(Dispatchers.Default) { input.render() }
                else -> cache.display(input, chat.id, message)
            }
            if (start != null) MessageStats.textNanos = start.elapsedNow().inWholeNanoseconds
            return value
        }

        suspend fun visibleText() = if (streaming) text() else replacement(message) ?: text()

        fun request(hideTags: Boolean, web: Boolean) = Request(
            input.value, if (streaming) null else replacement(message), hideTags,
            if (web && !message.fromUser && !streaming && !message.interrupted) chat.tavernFrontend else null,
            if (!streaming && !message.interrupted && chat.renderers.isNotEmpty()) pipeline.value else null
        )

        fun cachedText(request: Request): String? {
            if (streaming) return null
            val input = request.input
            return request.replacement ?: if (input.rules.isEmpty()) input.text else cache.cachedDisplay(input, chat.id, message)
        }

        fun cachedContent(request: Request, raw: String?): Prepared? {
            if (raw == null || request.pipeline != null || (request.hideTags || request.frontend != null) && '<' in raw) return null
            return cache.detection[raw]?.let { Prepared(raw, emptyList(), it) }
        }

        suspend fun content(request: Request, source: String): Prepared {
            val raw = request.replacement ?: text(request.input)
            val value = if (request.hideTags && '<' in raw) withContext(Dispatchers.Default) {
                ImageTags.replace(raw, "").trimEnd()
            } else raw
            val next = if (request.pipeline != null || request.frontend != null && '<' in value)
                prepare(value, request.frontend, source) else Prepared(value, emptyList())
            return if (next.pages.isEmpty()) next.copy(markdown = cache.isMarkdown(next.text)) else next
        }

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
            val prepared = Prepared(value, pages.mapIndexed { index, page ->
                val unchanged = originals.getOrNull(index)?.html == page.html
                val html = nodes.render(RenderPoint.AfterParse, page.html, chat.id, branch, message, cache, index,
                    deferUpdates = unchanged && nodes.hasIncrementalConsumers && page.helper != null && page.html.staticPanel())
                // 普通插件生成的网页不能继承角色脚本的会话权限。
                if (unchanged && html == page.html) page else page.copy(html = html, helper = null, isolated = true)
            })
            withContext(Dispatchers.Default) { prepared.markdownParts }
            return prepared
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
