package io.github.kineks0_0.luminaweave.sdk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.serialization.json.JsonObject

interface NativePlugin {
    val id: String
    val name: String
    val required: Set<String> get() = emptySet()
    val optional: Set<String> get() = emptySet()
    val renderNodes: List<RenderNode> get() = emptyList()
    val canGenerateSummaries: Boolean get() = false
    val canReadMemory: Boolean get() = false

    @Composable fun Settings(storage: PluginStorage) {}
    @Composable fun Panel(session: PluginSession) {}
}

enum class RenderPoint { AfterRegex, AfterParse }
enum class RenderCachePolicy { None, Memory, Persistent }

data class RenderContext(
    val chatId: Int, val branchId: Int, val messageId: Int, val revision: Int,
    val fromUser: Boolean, val pageIndex: Int? = null
)

/** 仅转换显示副本。返回 null 保留上游结果，pageIndex 非空表示已识别的网页。 */
class RenderNode(
    val id: String, val stage: RenderPoint, val priority: Int = 0,
    val cache: RenderCachePolicy = RenderCachePolicy.Memory, val version: String = "1",
    val incremental: Boolean = false,
    val render: suspend (input: String, context: RenderContext) -> String?
)

interface PluginCache {
    suspend fun read(id: String, input: String, messageId: Int? = null): String?
    suspend fun write(id: String, input: String, content: String, messageId: Int? = null)
}

data class Book(val id: String, val name: String)

interface HomePlugin : NativePlugin {
    @Composable
    fun Home(books: List<Book>, cover: @Composable (String, Modifier) -> Unit, open: (String) -> Unit)
}

data class Dialogue(
    val id: Int, val text: String, val extension: String?, val streaming: Boolean,
    val variables: JsonObject? = null,
    val extensions: Map<String, String> = emptyMap()
)

data class Message(
    val id: Int, val revision: Int, val fromUser: Boolean, val text: String,
    val extensions: Map<String, String> = emptyMap()
)

enum class MessageStage { Raw, Expanded, Display, Prompt, Compact }

data class ContextMessage(val id: Int, val revision: Int, val fromUser: Boolean, val text: String, val summarized: Boolean)

interface PluginSession {
    val chatId: Int
    val branchId: Int
    val size: Int
    val storage: PluginStorage
    val inventoryMapped: Boolean get() = false
    val locationMapped: Boolean get() = false
    fun message(index: Int): Message
    fun message(index: Int, stage: MessageStage): Message = message(index)
    fun context(recent: Int = size): List<ContextMessage> = emptyList()
    suspend fun generateSummaries(recent: Int) = context(recent)
    fun table(id: String, at: Int = size, where: Map<String, String> = emptyMap()): MemoryTable? = null
}

interface ChatPlugin : NativePlugin {
    val chatTitle: String
    val replyTitle: String
    val scene: String get() = ""

    @Composable
    fun Reply(line: Dialogue, portrait: @Composable (Modifier) -> Unit, choose: (String) -> Unit)

    @Composable
    fun Chat(
        session: PluginSession, count: Int, line: (Int) -> Dialogue, busy: Boolean, portrait: @Composable (Modifier) -> Unit,
        panel: @Composable (Int) -> Unit, choose: (Int, String) -> Unit, branches: () -> Unit,
        original: (Int) -> Unit, send: () -> Unit
    )
}

sealed interface RequestGroup {
    data object Default : RequestGroup
    data class Named(val name: String) : RequestGroup
    data object Separate : RequestGroup
}

data class OutputField(
    val instruction: String, val example: JsonObject, val group: RequestGroup = RequestGroup.Default,
    val key: String = "", val history: Int = 2, val structure: String = ""
)

interface OutputPlugin : NativePlugin {
    fun fields(): List<OutputField> = emptyList()
    fun fields(session: PluginSession, input: String): List<OutputField> = fields()
    suspend fun completed(session: PluginSession) {}
    fun receive(field: OutputField, data: JsonObject): JsonObject?
}

/** 当前代码块的渲染诊断。错误消失时传入 null。 */
val LocalBlockDiagnostics = compositionLocalOf<((String?) -> Unit)?> { null }

interface MarkdownBlockPlugin : NativePlugin {
    val language: String
    val instruction: String

    @Composable
    fun Render(
        source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
        choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
    )
}
