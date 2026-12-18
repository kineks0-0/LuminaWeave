package io.github.kineks0_0.luminaweave.domain.chat

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.plugin.TavernFrames
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.Compression
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal class Branch(
    val id: Int,
    path: List<ChatMessage>,
    draft: String = "",
    awaitingFirstChunk: Boolean = false,
    visited: Long = 0,
    // 后续分叉共用开场版本 ID。-1 表示与卡片开场无关的原剧情。
    var opening: Int = -1,
    var position: Int = 0
) {
    val messages = path.toMutableStateList()
    var tavernFrames by mutableStateOf(TavernFrames())
    val tavernEvents = MutableSharedFlow<JsonArray>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun tavernEvent(name: String, arg: JsonPrimitive? = null) {
        tavernEvents.tryEmit(JsonArray(listOfNotNull(JsonPrimitive(name), arg)))
    }

    val summaries = mutableStateListOf<MemorySummary>()
    var compression by mutableStateOf<Compression?>(null)
    var backgroundCheck: Job? = null

    // 回看旧节点时不读取之后才生成的摘要。同一位置优先使用最近保存的版本。
    fun summaryAt(length: Int) = summaries.asReversed().asSequence().filter { it.at <= length }.maxByOrNull { it.at }

    var visited by mutableLongStateOf(visited)
    var draft by mutableStateOf(draft)
    // 首段前退出时保留这个标记，重启后可以用末条用户消息重试。
    var awaitingFirstChunk by mutableStateOf(awaitingFirstChunk)
    var error by mutableStateOf<String?>(null)
}
