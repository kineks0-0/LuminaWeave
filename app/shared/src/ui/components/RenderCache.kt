package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.ui.text.TextLayoutResult
import com.mikepenz.markdown.model.State
import io.github.kineks0_0.luminaweave.data.local.RenderStore
import io.github.kineks0_0.luminaweave.data.local.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import kotlin.time.TimeSource
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val updates = CoroutineScope(SupervisorJob())

internal class RenderStage<K : Any, V : Any>(
    private val capacity: Int, private val publish: Boolean = false, private val weight: (K, V) -> Int
) {
    // 每个阶段独立串行维护 LRU 和在途任务，计算仍使用共享线程池。
    val queue = Dispatchers.Default.limitedParallelism(1)
    private val entries = LinkedHashMap<K, V>(16, .75f, true)
    private val pending = mutableMapOf<K, CompletableDeferred<V?>>()
    // 仅为需要首帧恢复的阶段发布只读结果，不向界面暴露 LRU。
    @Volatile private var ready = persistentHashMapOf<K, V>()
    fun prepared(key: K) = ready[key]
    private var used = 0
    @Volatile var hits = 0
        private set
    @Volatile var diskHits = 0
        private set
    @Volatile var misses = 0
        private set
    @Volatile var lastNanos = 0L
        private set
    val hitRate get() = (hits + diskHits) * 100L / (hits + diskHits + misses).coerceAtLeast(1)

    private fun get(key: K): V? = entries[key]?.also { hits++ }
    suspend fun read(key: K) = withContext(queue) { get(key) }

    fun update(key: K, change: (V) -> V) {
        updates.launch(queue) { entries[key]?.let { put(key, change(it)) } }
    }

    suspend fun compute(key: K, block: suspend () -> V): V = load(key) {
        val start = TimeSource.Monotonic.markNow()
        val value = block()
        store(key, value, start.elapsedNow().inWholeNanoseconds)
        value
    }

    // 首个调用方离屏时，仍在等待的组件接手任务。失败不进入缓存。
    suspend fun load(key: K, compute: suspend () -> V): V = withContext(queue) {
        while (true) {
            get(key)?.let { return@withContext it }
            val running = pending[key] ?: break
            running.await()?.let { return@withContext it }
            currentCoroutineContext().ensureActive()
        }
        val result = CompletableDeferred<V?>()
        pending[key] = result
        try {
            withContext(Dispatchers.Default) { compute() }.also { result.complete(it) }
        } catch (e: CancellationException) {
            pending.remove(key)
            result.complete(null)
            throw e
        } catch (e: Throwable) {
            result.completeExceptionally(e)
            throw e
        } finally {
            pending.remove(key, result)
        }
    }

    suspend fun store(key: K, value: V, nanos: Long, fromDisk: Boolean = false) = withContext(queue) {
        if (fromDisk) diskHits++ else {
            misses++
            lastNanos = nanos
        }
        put(key, value)
    }

    private fun put(key: K, value: V) {
        val cost = weight(key, value)
        if (cost > capacity) return
        entries.put(key, value)?.let { used -= weight(key, it) }
        used += cost
        var next = if (publish) ready.putting(key, value) else null
        while (used > capacity || entries.size > 256) {
            val oldest = entries.entries.first()
            used -= weight(oldest.key, oldest.value)
            next = next?.removing(oldest.key)
            entries.remove(oldest.key)
        }
        if (next != null) ready = next
    }
}

internal data class PageInput(val plugin: PluginPackage, val text: String)

internal class RenderCache(val store: RenderStore? = null) {
    // 除条数上限外按文本字符数淘汰，语法树单独限制，避免长消息挤掉其他阶段。
    val regex = RenderStage<DisplayInput, String>(512_000, publish = true) { input, output -> input.text.length + output.length }
    // 同一输入可供多条消息复用，落库则按会话、消息和正文版本记录最后一次使用的规则。
    private val savedInputs = RenderStage<Triple<Int, Int, Int>, DisplayInput>(512_000) { _, input -> input.text.length }
    val pages = RenderStage<PageInput, List<TavernPage>>(512_000) { input, pages ->
        val shared = pages.firstOrNull()?.helper
        input.text.length + shared.orEmpty().length + pages.sumOf {
            it.html.length + if (it.helper === shared) 0 else it.helper.orEmpty().length
        }
    }
    val nodes = RenderStage<String, String>(512_000) { key, output -> key.length + output.length }
    val detection = RenderStage<String, Boolean>(512_000) { text, _ -> text.length }
    val markdown = RenderStage<String, State>(256_000, publish = true) { text, _ -> text.length }

    val profiles = RenderStage<HeightInput, HeightProfile>(512_000, publish = true) { input, _ -> input.text.length }
    val markdownSizes = RenderStage<LayoutInput, MarkdownLayout>(512_000, publish = true) { input, _ -> input.text.length }
    val plainSizes = RenderStage<LayoutInput, List<TextLayoutResult>>(128_000, publish = true) { input, _ -> input.text.length }
    val imageSizes = RenderStage<String, androidx.compose.ui.geometry.Size>(256, publish = true) { _, _ -> 1 }
    val heights = RenderStage<Pair<Int, Int>, CachedHeight>(256, publish = true) { _, _ -> 1 }

    // 酒馆同步回调只能消费已发布的结果。首次转换仍遵循插件的同步协议。
    fun display(input: DisplayInput): String = regex.prepared(input) ?: input.render().also { text ->
        updates.launch(regex.queue) { regex.store(input, text, 0) }
    }

    suspend fun render(input: DisplayInput) = regex.compute(input) { input.render() }

    fun recordHeight(chat: Int, message: ChatMessage, value: CachedHeight) {
        updates.launch(heights.queue) { heights.store(chat to message.id, value, 0) }
        store?.saveHeight(chat, message, value)
    }

    suspend fun display(input: DisplayInput, chat: Int, message: ChatMessage): String = withContext(Dispatchers.Default) {
        if (store == null) return@withContext render(input)
        val key = Triple(chat, message.id, message.contentRevision)
        val previous = savedInputs.read(key)
        val memory = regex.read(input)
        if (memory != null && previous == input) return@withContext memory

        // 规则切换后，历史页携带的缓存可能早已被后续写入覆盖。
        val saved = if (previous == null || previous == input) message.cachedDisplay else null
        val signature = saved?.let { withContext(Dispatchers.Default) { input.signature() } }
        val result = if (saved != null && saved.signature == signature) {
            regex.store(input, saved.text, 0, fromDisk = true)
            detection.store(saved.text, saved.markdown, 0, fromDisk = true)
            saved.text
        } else {
            val text = memory ?: render(input)
            store.saveDisplay(chat, message, input, signature, text, isMarkdown(text))
            text
        }
        savedInputs.store(key, input, 0)
        result
    }

    suspend fun isMarkdown(text: String) = detection.compute(text) { hasMarkdown(text) }
}
