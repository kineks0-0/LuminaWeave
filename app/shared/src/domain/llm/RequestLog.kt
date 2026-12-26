package io.github.kineks0_0.luminaweave.domain.llm

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

private const val MaxRequests = 100

internal enum class RequestPart { Request, Response, Reply }

internal data class RequestTrace(
    val overview: String, val request: String, val response: String, val reply: String = "",
    val uiDecision: RequestTrace? = null, val directory: File? = null, val hasReply: Boolean = reply.isNotEmpty(),
    val inputs: List<LibraryImage> = emptyList(), val output: LibraryImage? = null,
    val renderErrors: SnapshotStateMap<String, String> = mutableStateMapOf()
) {
    fun text(part: RequestPart): String? {
        if (directory != null) return try {
            directory.resolve(part.name).readText()
        } catch (_: IOException) { null }
        return when (part) {
            RequestPart.Request -> request
            RequestPart.Response -> response
            RequestPart.Reply -> reply
        }
    }
}

internal data class ModelRequest(
    val id: Long, val time: Long, val purpose: String, val service: String, val model: String,
    val trace: RequestTrace? = null, val error: String? = null, val duration: Long? = null
)

internal class RequestLog(private val directory: File? = null) {
    // 写入、淘汰和关闭时的清理按顺序执行，避免旧请求在清空后重新写入。
    companion object {
        private val nextId = AtomicLong()
        private val files = Dispatchers.IO.limitedParallelism(1)
        private val cleanup = CoroutineScope(files)
        fun clearCache(directory: File?) {
            if (directory != null) cleanup.launch { directory.deleteRecursively() }
        }
    }

    private var closed = false
    private val requests = MutableStateFlow(emptyList<ModelRequest>())
    val records = requests.asStateFlow()
    private val entries = mutableStateMapOf<Pair<Int, Int>, RequestTrace>()
    private val order = ArrayDeque<Pair<Int, Int>>()

    @Synchronized
    fun start(purpose: String, service: String, model: String): ModelRequest? {
        if (closed) return null
        val request = ModelRequest(nextId.incrementAndGet(), System.currentTimeMillis(), purpose, service, model)
        val previous = requests.getAndUpdate { listOf(request) + it.take(MaxRequests - 1) }
        clearCache(previous.getOrNull(MaxRequests - 1)?.trace?.directory)
        return request
    }

    suspend fun finish(
        entry: ModelRequest, body: RequestTrace, error: String?, duration: Long,
        inputs: List<ByteArray> = emptyList(), output: ByteArray? = null
    ): RequestTrace = withContext(files) {
        if (entry !in requests.value) return@withContext RequestTrace(body.overview, "", "")
        val folder = directory?.resolve(entry.id.toString())
        fun picture(name: String, bytes: ByteArray): LibraryImage {
            if (folder == null) return LibraryImage.Bytes(bytes)
            val file = folder.resolve(name)
            file.writeBytes(bytes)
            return LibraryImage.Stored(file.path) {
                try { file.readBytes() } catch (_: IOException) { null }
            }
        }
        val trace = try {
            if (folder != null) {
                folder.mkdirs()
                for (part in RequestPart.entries) {
                    if (part != RequestPart.Reply || body.hasReply)
                        folder.resolve(part.name).writeText(body.text(part).orEmpty())
                }
            }
            val stored = if (folder == null) body else body.copy(request = "", response = "", reply = "", directory = folder)
            stored.copy(inputs = inputs.mapIndexed { i, bytes -> picture("in-$i", bytes) },
                output = output?.let { picture("out", it) })
        } catch (_: IOException) {
            RequestTrace(body.overview, "", "", directory = folder)
        }
        val completed = entry.copy(trace = trace, error = error, duration = duration)
        requests.update { all -> all.map { if (it.id == entry.id) completed else it } }
        if (requests.value.none { it.id == entry.id }) folder?.deleteRecursively()
        trace
    }

    @Synchronized
    fun close() {
        closed = true
        requests.value = emptyList()
        entries.clear()
        order.clear()
        clearCache(directory)
    }

    operator fun get(chat: Int, message: Int) = entries[chat to message]

    operator fun set(chat: Int, message: Int, trace: RequestTrace) {
        val key = chat to message
        order.remove(key)
        order.addLast(key)
        entries[key] = trace
        if (order.size > MaxRequests) entries.remove(order.removeFirst())
    }

    fun removeChat(chat: Int) {
        order.removeAll { it.first == chat }
        entries.keys.removeAll { it.first == chat }
    }
}
