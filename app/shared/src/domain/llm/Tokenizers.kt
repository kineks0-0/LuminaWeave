package io.github.kineks0_0.luminaweave.domain.llm

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

internal enum class ResourceState { Missing, Downloading, Ready, Failed }

internal object Tokenizers {
    private var directory: File? = null
    private val states = mutableStateMapOf<TokenResource, ResourceState>()
    private val progress = mutableStateMapOf<TokenResource, Int>()
    private val http by lazy { OkHttpClient() }
    private val lock = Any()
    private var loaded: Counter? = null
    var revision by mutableIntStateOf(0)
        private set

    private class Counter(val key: TokenResource, json: String) {
        private val engine = TextTokenizer(key, json)
        var processed = 0L
            private set
        private val counts = LinkedHashMap<String, Int>(128, 0.75f, true)
        fun count(text: String): Int {
            counts[text]?.let { return it }
            val n = engine.count(text)
            processed += text.length
            if (text.length <= 8192) {
                if (counts.size >= 512) counts.remove(counts.keys.first())
                counts[text] = n
            }
            return n
        }
    }

    fun configure(folder: File) {
        if (folder == directory) return
        synchronized(lock) { loaded = null }
        directory = folder
        states.clear()
        progress.clear()
        for (key in TokenResource.entries) {
            if (file(key).isFile) states[key] = ResourceState.Ready
        }
    }

    private fun file(key: TokenResource) = File(directory, "${key.id}.json")
    fun state(key: TokenResource) = states[key] ?: ResourceState.Missing

    fun downloadSizes() = TokenResource.entries.filter { state(it) == ResourceState.Ready }
        .associateWith { file(it).length() }

    private fun partials(): List<File> {
        val dir = directory ?: return emptyList()
        return TokenResource.entries.filter { state(it) != ResourceState.Downloading }
            .map { File(dir, "${it.id}.part") }.filter { it.isFile }
    }

    fun partialBytes() = partials().sumOf { it.length() }
    fun clearPartials() = partials().all { it.delete() }

    fun percent(key: TokenResource) = progress[key] ?: 0

    suspend fun firstUse(key: TokenResource): Boolean = withContext(Dispatchers.IO) {
        val dir = directory ?: return@withContext false
        if (state(key) != ResourceState.Missing) return@withContext false
        runCatching {
            dir.mkdirs()
            File(dir, "${key.id}.asked").createNewFile()
        }.getOrDefault(false)
    }

    private val downloads = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun download(key: TokenResource) = downloads.launch { downloadResource(key) }

    private suspend fun downloadResource(key: TokenResource) {
        val dir = directory ?: return
        if (state(key) == ResourceState.Downloading) return
        progress[key] = 0
        states[key] = ResourceState.Downloading
        val success = withContext(Dispatchers.IO) {
            val temp = File(dir, "${key.id}.part")
            try {
                dir.mkdirs()
                val url = "https://huggingface.co/${key.repo}/resolve/${key.revision}/tokenizer.json"
                http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    check(response.isSuccessful)
                    val input = response.body.byteStream()
                    val total = response.body.contentLength().takeIf { it > 0 } ?: key.sizeBytes.toLong()
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var received = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            received += n
                            progress[key] = (received * 100 / total).toInt().coerceAtMost(99)
                        }
                    }
                    progress[key] = 100
                }
                synchronized(lock) {
                    loaded = null
                    val counter = Counter(key, temp.readText())
                    check(temp.renameTo(file(key)))
                    loaded = counter
                }
                true
            } catch (_: Exception) {
                false
            } finally {
                temp.delete()
            }
        }
        states[key] = if (success) ResourceState.Ready else ResourceState.Failed
        revision++
    }

    fun remove(key: TokenResource) {
        if (file(key).delete()) {
            synchronized(lock) { if (loaded?.key == key) loaded = null }
            states[key] = ResourceState.Missing
            revision++
        }
    }

    fun count(key: TokenResource, parts: List<PromptPart>): Int? {
        if (state(key) != ResourceState.Ready) return null
        return try {
            synchronized(lock) {
                // Kotensor 的词片缓存随实例存活。限制每个实例实际分词的字符量。
                val counter = loaded?.takeIf { it.key == key && it.processed < 1_000_000 } ?: run {
                    loaded = null
                    Counter(key, file(key).readText()).also { loaded = it }
                }
                parts.sumOf { counter.count(it.text) }
            }
        } catch (_: Exception) {
            states[key] = ResourceState.Failed
            null
        }
    }
}
