package io.github.kineks0_0.luminaweave.ui.chat.components.message

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.plugins.request.ImageTags
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.render.RenderPipeline
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPages
import io.github.kineks0_0.luminaweave.data.local.conversation.prepareTavernHistory
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.StoppedReply
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.needsStoryForDisplay
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.DisplayOffsets
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.render.*
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

private val standalonePage = Regex("""<(?:!doctype|html|head|body|script|iframe|object|embed)\b""", RegexOption.IGNORE_CASE)
internal fun String.staticPanel() = !standalonePage.containsMatchIn(this)

// 当前分支保留最近显示的正文。跨页面复用各阶段的输入和结果。
internal class MessageDisplay(
    private val chat: Conversation, val cache: RenderCache = RenderCache(),
    private val loading: () -> Boolean = { false }, private val scriptProfile: () -> String? = { null },
    private val live: () -> Boolean = { false }
) {
    private val shown = RenderStage<Pair<Int, Int>, Pair<Request, Prepared>>(64, publish = true) { _, _ -> 1 }
    val pending = mutableSetOf<Int>()

    suspend fun prepareStory() = chat.prepareTavernHistory()

    // 摘要有效性校验可能读取当前分页窗口外的原文。
    val history = snapshotFlow {
        if (chat.active.summaries.isEmpty()) null else chat.memory.history(path = chat.transcriptPath)
    }.flowOn(Dispatchers.Default)

    data class Request(
        val input: DisplayInput, val replacement: String?, val hideTags: Boolean,
        val frontend: PluginPackage?, val pipeline: RenderPipeline?
    ) {
        fun plainSnapshot(): Prepared? {
            val text = input.text
            if (text.length > MessageBlockSize || input.rules.isNotEmpty() || replacement != null || pipeline != null) return null
            if ((hideTags || frontend != null) && '<' in text) return null
            return if (hasMarkdown(text)) null else Prepared(text)
        }
    }

    val pipeline = derivedStateOf { RenderPipeline(chat.renderers, chat.tavernFrontend.takeIf { live() }) }
    data class Prepared(
        val text: String, val pages: List<TavernPage> = emptyList(), val panelProfile: String? = null,
        val parts: List<MessagePart> = messageParts(text, pages.map { it.range }),
        val offsets: DisplayOffsets? = null
    ) {
        inline fun withDocuments(load: (String) -> MarkdownDocument): Prepared {
            if (parts.none { it.markdown }) return this
            return copy(parts = parts.map { if (it.markdown) it.copy(document = load(it.text)) else it })
        }

        val pacedText = if (pages.isEmpty() && parts.size > 1) text.replace(HtmlSlot, '\n') else text
        val markdown get() = pages.isEmpty() && parts.first().markdown
        val needsLayout get() = pages.isEmpty() && (markdown || text.length > MessageBlockSize)
        val retainPreview get() = needsLayout || pages.isNotEmpty() && parts.any { it.document?.state?.needsViewport == true }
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

    fun waitingForMirror(message: ChatMessage) = !message.fromUser && !message.interrupted &&
        live() && !hasDisplay(message) && (!chat.storyReady || loading())

    inner class Entry(val message: ChatMessage, val depth: Int, val streaming: Boolean) {
        val owner get() = this@MessageDisplay
        val input = derivedStateOf(structuralEqualityPolicy()) { chat.displayInput(message, depth) }
        val foldStreamingPages get() = chat.tavernFrontend != null

        suspend fun text(): String {
            message.page?.preload()
            if (!chat.storyReady && message.needsStoryForDisplay()) prepareStory()
            return text(input.value)
        }

        private suspend fun text(input: DisplayInput): String = MessageStats.measureText {
            val web = streaming && foldStreamingPages
            when {
                !web && input.rules.isEmpty() -> input.text
                streaming -> withContext(Dispatchers.Default) { input.stream(web) }
                else -> cache.display(input, chat.id, message)
            }
        }

        suspend fun visibleText() = if (streaming) text() else replacement(message) ?: text()

        fun request(hideTags: Boolean, web: Boolean) = Request(
            input.value, if (streaming) null else replacement(message), hideTags,
            if (web && !message.fromUser && !streaming && !message.interrupted) chat.tavernFrontend else null,
            if (!streaming && !message.interrupted && chat.renderers.isNotEmpty()) pipeline.value else null
        )

        private val key = message.id to message.contentRevision
        fun ready(request: Request): Prepared? {
            val saved = shown.prepared(key)?.takeIf { it.first == request }?.second ?: return null
            return saved.withDocuments { cache.markdown.prepared(it) ?: return null }
        }

        suspend fun present(request: Request, source: String): Prepared {
            val cached = shown.read(key)?.takeIf { it.first == request }?.second
            val next = cached ?: content(request, source)
            val prepared = next.withDocuments { prepareMarkdown(it, cache) }
            // 分支只记录正文和分段。语法树由有容量限制的 Markdown 缓存持有，动态节点重新进入时重跑。
            if (cached == null && request.pipeline == null && next.pages.isEmpty()) shown.store(key, request to next, 0)
            return prepared
        }

        private suspend fun content(request: Request, source: String): Prepared {
            val raw = request.replacement ?: text(request.input)
            val value = if (request.hideTags && '<' in raw) withContext(Dispatchers.Default) {
                ImageTags.replace(raw, "").trimEnd()
            } else raw
            val next = if (request.pipeline != null || request.frontend != null && '<' in value)
                prepare(value, request.frontend, source) else Prepared(value, emptyList())
            if (next.pages.isNotEmpty() || !cache.isMarkdown(next.text)) return next
            return next.copy(parts = listOf(MessagePart(next.text, markdown = true)))
        }

        suspend fun preload(frontend: PluginPackage, source: String, visible: Prepared?): Prepared? {
            val value = visibleText()
            if (chat.renderers.isEmpty()) {
                if ('<' !in value) return null
                if (visible?.text == value && visible.pages == cached(frontend, value)) return visible
            }
            return prepare(value, frontend, source)
        }

        // 预加载与可见消息共用相同的处理顺序。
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
            val rendered = pages.mapIndexed { index, page ->
                val unchanged = originals.getOrNull(index)?.html == page.html
                val html = nodes.render(RenderPoint.AfterParse, page.html, chat.id, branch, message, cache, index,
                    deferUpdates = unchanged && nodes.hasIncrementalConsumers && page.helper != null && page.html.staticPanel())
                // 普通插件生成的网页不能继承角色脚本的会话权限。
                if (unchanged && html == page.html) page else page.copy(html = html, helper = null, isolated = true)
            }
            return withContext(Dispatchers.Default) {
                val script = scriptProfile()
                val profile = if (chat.renderers.isEmpty()) script else script.orEmpty() + "/" + nodes.profile
                Prepared(value, rendered, panelProfile = profile)
            }
        }

        suspend fun cached(frontend: PluginPackage, value: String) = cache.pages.read(PageInput(frontend, value))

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

    fun entry(message: ChatMessage, depth: Int, streaming: Boolean = false) = Entry(message, depth, streaming)
}

internal class MessageContent(
    request: MessageDisplay.Request, val preview: MessageDisplay.Prepared?, val prepared: MessageDisplay.Prepared?,
    val pending: Boolean, val fromStream: Boolean, val onReady: (() -> Unit)?, val paceLayout: Boolean = false
) {
    val frontend = request.frontend
    val ready = preview != null || prepared != null && onReady == null
    // 还没有定稿时，原文只用于查找匹配的占位尺寸。
    val layoutText = prepared?.text ?: preview?.text ?: request.replacement ?: request.input.text
    val trackHeight get() = prepared == null || prepared.needsLayout ||
        prepared.pages.isEmpty() && frontend != null && '<' in layoutText
}

// 生成中的输入可以合并。一次只准备一个完整版本，离开当前消息后不再接收旧任务的结果。
@Composable
internal fun MessageDisplay.Entry.contentState(
    hideTags: Boolean, web: Boolean, source: String, replay: ReplyReplay?, playback: ReplyPlayback
): MessageContent {
    val request = request(hideTags, web)
    val previewState = remember(owner, message.id, message.contentRevision, playback) {
        mutableStateOf(if (streaming) playback.current else null)
    }
    var lastStream by previewState
    val playing = !streaming && lastStream != null && !message.interrupted && message.extension(StoppedReply) == null &&
        LocalMotionScale.current > 0 && when (LocalStreamingAnimation.current) {
            StreamingAnimation.Blur, StreamingAnimation.Fade -> playback.hasPendingReveal(request.input.text)
            else -> false
        }
    val preview = if (streaming || playing) {
        val input = if (replay == null) request.input else request.input.copy(text = replay.text)
        key(previewState) {
            rememberStreamContent(input.text, input, foldStreamingPages, previewState)
        }
    } else lastStream
    if (streaming) return MessageContent(request, preview, null, pending = false, fromStream = true, onReady = null)
    // 同一条消息的动态节点可以沿用上一版，编辑和切换分支必须重新取值。
    var previous by remember(this, request.frontend, request.pipeline) { mutableStateOf<MessageDisplay.Prepared?>(null) }
    val direct = remember(request) { request.plainSnapshot() }
    val result = direct ?: renderState(this, request, { ready(request) }) {
        present(request, source)
    }.value
    val prepared = result ?: previous
    val fromStream = lastStream != null
    // 定稿预排版与末段渐显并行，两者都完成后才撤下预览。
    var measuring by remember(prepared) {
        mutableStateOf(if (fromStream) prepared?.retainPreview == true else prepared?.needsLayout == true)
    }
    val retain = fromStream && (playing || prepared == null || measuring)
    SideEffect {
        previous = prepared
        if (!retain) lastStream = null
    }
    val onReady: (() -> Unit)? = if (measuring) ({ measuring = false }) else null
    // 只借用尚未出完的文字时间，最后一组渐显可能随时结束。
    val paceLayout = measuring && playing && playback.hasPendingText(request.input.text)
    return MessageContent(request, if (retain) preview else null, prepared, result == null, fromStream, onReady, paceLayout)
}
