package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.ChatStore
import io.github.kineks0_0.luminaweave.data.local.clearWebFrames
import io.github.kineks0_0.luminaweave.data.local.deleteFrames
import io.github.kineks0_0.luminaweave.data.local.readSizes
import io.github.kineks0_0.luminaweave.data.local.saveWebFrame
import io.github.kineks0_0.luminaweave.data.local.webFrame
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameSize
import kotlinx.coroutines.*

internal class WebFrames(private val state: AppState, private val store: ChatStore?) {
    val sizes = linkedMapOf<WebFrameKey, WebFrameSize>()
    val usage = mutableStateOf(0 to 0L)

    fun restore(saved: Map<WebFrameKey, WebFrameSize>) {
        sizes.putAll(saved)
        updateUsage()
    }

    private fun updateUsage() {
        usage.value = sizes.size to sizes.values.sumOf { it.bytes.toLong() }
    }

    fun trim(limit: Int) {
        while (sizes.size > limit) {
            val oldest = sizes.keys.first()
            sizes.remove(oldest)
            pending.remove(oldest)?.cancel()
        }
        updateUsage()
    }

    private val pending = mutableMapOf<WebFrameKey, Job>()
    private val encoder = Dispatchers.Default.limitedParallelism(1)

    init {
        state.events.subscribe("host:webFrames") { forget(it.chatId, it.messageId) }
    }

    fun forget(chat: Int? = null, message: Int? = null) {
        forgetSizes(chat, message)
        if (chat == null) store?.clearWebFrames()
    }

    suspend fun clear(): Boolean {
        pending.values.forEach { it.cancel() }
        pending.clear()
        if (store != null && !store.deleteFrames()) {
            // 未完成的截图可能占用了已有快照的位置，按实际落盘结果恢复。
            store.writer.awaitResult { frames().readSizes() }?.let {
                sizes.clear()
                restore(it)
            }
            return false
        }
        sizes.clear()
        updateUsage()
        return true
    }

    private fun forgetSizes(chat: Int?, message: Int?) {
        for (key in sizes.keys.toList()) {
            if ((chat == null || chat == key.chat) && (message == null || message == key.message)) {
                pending.remove(key)?.cancel()
                sizes.remove(key)
            }
        }
        updateUsage()
    }

    fun save(
        key: WebFrameKey, size: WebFrameSize, html: String,
        prepare: suspend () -> Unit = {}, encode: () -> ByteArray
    ): Job? {
        if (store == null || !state.webPreferences.preview.enabled) return null
        pending.remove(key)?.cancel()
        sizes.remove(key)
        sizes[key] = size
        trim(state.webPreferences.preview.capacity)
        val job = state.viewModelScope.launch {
            prepare()
            val bytes = withContext(encoder) { encode() }
            sizes[key] = size.copy(bytes = bytes.size)
            updateUsage()
            store.saveWebFrame(key, size, html, bytes, state.webPreferences.preview.capacity)
            pending.remove(key)
        }
        pending[key] = job
        return job
    }

    suspend fun read(key: WebFrameKey, html: String): ByteArray? {
        pending[key]?.join()
        return store?.webFrame(key, html)
    }
}
