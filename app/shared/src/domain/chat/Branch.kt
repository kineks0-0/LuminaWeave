package io.github.kineks0_0.luminaweave.domain.chat

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.MvuPreview
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.RecompressionStatus
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.domain.summary.Compression
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// 消息 ID 唯一且父节点固定，同一末端对应同一条路径。树只从快照读取 ID 和父子关系。
private object SameBranchPath : SnapshotMutationPolicy<List<ChatMessage>> {
    override fun equivalent(a: List<ChatMessage>, b: List<ChatMessage>) =
        a.size == b.size && a.lastOrNull()?.id == b.lastOrNull()?.id
}

internal class Branch(
    val id: Int,
    path: List<ChatMessage>,
    draft: String = "",
    awaitingFirstChunk: Boolean = false,
    visited: Long = 0,
    // 后续分叉共用开场版本 ID。-1 表示与卡片开场无关的原剧情。
    opening: Int = -1,
    var position: Int = 0
) {
    var opening by mutableIntStateOf(opening)
    val messages = path.toMutableStateList()

    // 首段之后只有末行订阅实时消息。列表和分支树共享首段时的不可变快照。
    private var streamingPath by mutableStateOf<List<ChatMessage>?>(null, referentialEqualityPolicy())
    val rows get() = streamingPath ?: messages.toList()
    val treePath by derivedStateOf(SameBranchPath) { rows }

    fun startReply(first: ChatMessage) {
        messages.add(first)
        streamingPath = messages.toList()
    }

    fun endReply() {
        streamingPath = null
    }

    fun replaceMessage(index: Int, message: ChatMessage) {
        messages[index] = message
        // 生成期间历史楼层仍能提交卡片操作和插件扩展。
        if (streamingPath != null) streamingPath = messages.toList()
    }

    fun rowAt(index: Int, original: ChatMessage): ChatMessage {
        val path = rows
        val row = if (index == path.lastIndex && streamingPath != null) messages.lastOrNull() else path.getOrNull(index)
        return row?.takeIf { it.id == original.id } ?: original
    }

    private var frames by mutableStateOf(TavernFrames(), referentialEqualityPolicy())
    var tavernGlobals by mutableStateOf<JsonObject?>(null)
        private set
    var tavernFrames: TavernFrames
        get() = frames
        set(value) {
            frames = value
            tavernGlobals = value.global
        }
    val tavernEvents = MutableSharedFlow<JsonArray>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    var cardChanges: JsonArray? = null
    var generationStart: JsonArray? = null
        private set

    // 角色脚本可能晚于首段回复挂载，只向新订阅者补发当前轮次的开始事件。
    val scriptEvents get() = tavernEvents.onSubscription { generationStart?.let { emit(it) } }

    fun tavernEvent(name: String, vararg args: JsonElement) {
        val event = JsonArray(listOf(JsonPrimitive(name), *args))
        when (name) {
            "generation_started" -> generationStart = event
            "generation_ended", "generation_stopped" -> generationStart = null
        }
        tavernEvents.tryEmit(event)
    }

    var memoryVersion by mutableIntStateOf(0)
    var previousMemoryVersion by mutableStateOf<Int?>(null)
    val summaries = mutableStateListOf<MemorySummary>()
    var compression by mutableStateOf<Compression?>(null)
    var organizing by mutableStateOf<Job?>(null)
    var recompression by mutableStateOf<RecompressionStatus?>(null)
    var memoryError by mutableStateOf<String?>(null)
    var extractionStatus by mutableStateOf<String?>(null)
    var analysis by mutableStateOf<Job?>(null)
    var analysisPreview by mutableStateOf<MvuPreview?>(null)
    var analysisError by mutableStateOf<String?>(null)
    val variableWrites = kotlinx.coroutines.sync.Mutex()
    var backgroundCheck: Job? = null
    var replyPrediction: ReplyPrediction? = null

    // 回看旧节点时不读取之后才生成的摘要。同一位置优先使用最近保存的版本。
    fun summaryAt(length: Int) = summaries.asReversed().asSequence()
        .filter { it.kind != SummaryKind.Overview && !it.stale && it.at <= length }.maxByOrNull { it.covered }

    var visited by mutableLongStateOf(visited)
    var draft by mutableStateOf(draft)
    var draftData by mutableStateOf<String?>(null)
    // 首段前退出时保留这个标记，重启后可以用末条用户消息重试。
    var awaitingFirstChunk by mutableStateOf(awaitingFirstChunk)
    var error by mutableStateOf<String?>(null)
}
