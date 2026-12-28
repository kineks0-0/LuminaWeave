package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import com.mikepenz.markdown.model.State
import io.github.kineks0_0.luminaweave.data.local.RenderStore
import io.github.kineks0_0.luminaweave.data.local.signature
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal val LocalRenderCache = staticCompositionLocalOf<RenderCache?> { null }

// 仅由界面线程读写。后台任务完成后回到界面线程提交结果。
internal class RenderStage<K : Any, V : Any>(
    private val capacity: Int, private val weight: (K, V) -> Int
) {
    private val entries = LinkedHashMap<K, V>(16, .75f, true)
    private val pending = mutableMapOf<K, CompletableDeferred<V?>>()
    private var used = 0
    var hits = 0
        private set
    var diskHits = 0
        private set
    var misses = 0
        private set
    var lastNanos = 0L
        private set
    val hitRate get() = (hits + diskHits) * 100L / (hits + diskHits + misses).coerceAtLeast(1)

    operator fun get(key: K): V? = entries[key]?.also { hits++ }

    inline fun getOrCompute(key: K, compute: () -> V): V {
        get(key)?.let { return it }
        val start = TimeSource.Monotonic.markNow()
        return compute().also { store(key, it, start.elapsedNow().inWholeNanoseconds) }
    }

    // 首个调用方离屏时，仍在等待的组件接手任务。失败不进入缓存。
    suspend fun load(key: K, compute: suspend () -> V): V {
        while (true) {
            get(key)?.let { return it }
            val running = pending[key] ?: break
            running.await()?.let { return it }
            currentCoroutineContext().ensureActive()
        }
        val result = CompletableDeferred<V?>()
        pending[key] = result
        try {
            return compute().also { result.complete(it) }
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

    fun store(key: K, value: V, nanos: Long, fromDisk: Boolean = false) {
        if (fromDisk) diskHits++ else {
            misses++
            lastNanos = nanos
        }
        val cost = weight(key, value)
        if (cost > capacity) return
        entries.put(key, value)?.let { used -= weight(key, it) }
        used += cost
        while (used > capacity || entries.size > 256) {
            val oldest = entries.entries.first()
            used -= weight(oldest.key, oldest.value)
            entries.remove(oldest.key)
        }
    }
}

internal data class PageInput(val plugin: PluginPackage, val text: String)

internal class RenderCache(val store: RenderStore? = null) {
    // 除条数上限外按文本字符数淘汰，语法树单独限制，避免长消息挤掉其他阶段。
    val regex = RenderStage<DisplayInput, String>(512_000) { input, output -> input.text.length + output.length }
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
    val markdown = RenderStage<String, State>(256_000) { text, _ -> text.length }

    val markdownSizes = RenderStage<LayoutInput, Array<IntSize?>>(512_000) { input, _ -> input.text.length }
    val plainSizes = RenderStage<LayoutInput, List<TextLayoutResult>>(128_000) { input, _ -> input.text.length }
    val imageSizes = RenderStage<String, androidx.compose.ui.geometry.Size>(256) { _, _ -> 1 }
    val heights = RenderStage<Pair<Int, Int>, CachedHeight>(256) { _, _ -> 1 }

    fun display(input: DisplayInput) = regex.getOrCompute(input) { input.render() }

    suspend fun render(input: DisplayInput) = regex.load(input) {
        val start = TimeSource.Monotonic.markNow()
        val text = withContext(Dispatchers.Default) { input.render() }
        regex.store(input, text, start.elapsedNow().inWholeNanoseconds)
        text
    }

    fun cachedDisplay(input: DisplayInput, chat: Int, message: ChatMessage): String? {
        if (store != null && savedInputs[Triple(chat, message.id, message.contentRevision)] != input) return null
        return regex[input]
    }

    suspend fun display(input: DisplayInput, chat: Int, message: ChatMessage): String {
        if (store == null) return render(input)
        val key = Triple(chat, message.id, message.contentRevision)
        val previous = savedInputs[key]
        val memory = regex[input]
        if (memory != null && previous == input) return memory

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
        return result
    }

    suspend fun isMarkdown(text: String) = detection.load(text) {
        val start = TimeSource.Monotonic.markNow()
        val result = withContext(Dispatchers.Default) { hasMarkdown(text) }
        detection.store(text, result, start.elapsedNow().inWholeNanoseconds)
        result
    }
}
