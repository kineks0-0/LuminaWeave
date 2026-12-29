package io.github.kineks0_0.luminaweave.ui.render

import androidx.compose.runtime.*
import com.mikepenz.markdown.model.State as MarkdownState
import com.mikepenz.markdown.model.parseMarkdown
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object MessageStats {
    @Volatile var enabled = false
    @Volatile var textNanos = 0L
    @Volatile var blockNanos = 0L

    inline fun <T> measureText(block: () -> T): T {
        if (!enabled) return block()
        val start = TimeSource.Monotonic.markNow()
        return block().also { textNanos = start.elapsedNow().inWholeNanoseconds }
    }
}

internal val LocalRenderCache = staticCompositionLocalOf<RenderCache?> { null }
internal val LocalChatVisible = compositionLocalOf { true }
internal val LocalChatSettled = compositionLocalOf { true }

// 每组输入独立持有展示状态。离屏时取消加载，仍可见的订阅者会接手未完成的任务。
@Composable
internal fun <T : Any> renderState(
    owner: Any?, input: Any, initial: () -> T? = { null }, load: suspend () -> T
): State<T?> {
    val state = remember(owner, input) { mutableStateOf(initial()) }
    LaunchedEffect(state) { state.value = withContext(Dispatchers.Default) { load() } }
    return state
}

@Composable
internal fun plainLayoutState(
    cache: RenderCache, input: LayoutInput, measure: suspend () -> PlainLayout
) = renderState(cache, input, { cache.plainSizes.prepared(input) }) {
    cache.plainSizes.compute(input, measure).also {
        if (MessageStats.enabled) MessageStats.blockNanos = cache.plainSizes.lastNanos
    }
}

@Composable
internal fun markdownState(cache: RenderCache?, text: String) =
    renderState(cache, text, { cache?.markdown?.prepared(text) }) { prepareMarkdown(text, cache) }

internal suspend fun prepareMarkdown(text: String, cache: RenderCache?): MarkdownDocument {
    suspend fun parse(): MarkdownDocument {
        val start = TimeSource.Monotonic.markNow()
        val result = withContext(Dispatchers.Default) { MarkdownDocument(parseMarkdown(tableDisplayText(text))) }
        if (result.state is MarkdownState.Success) cache?.markdown?.store(text, result, start.elapsedNow().inWholeNanoseconds)
        return result
    }
    return cache?.markdown?.load(text) { parse() } ?: parse()
}
