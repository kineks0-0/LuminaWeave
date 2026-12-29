package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableUsage
import io.github.kineks0_0.luminaweave.domain.regex.PromptFilter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// FurryBar 不含时区，保留消息产生时的本地时间。
internal fun messageTime() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())

internal const val HistoryPageSize = 50

internal data class CachedDisplay(val signature: String, val text: String, val markdown: Boolean)
internal data class CardSize(val width: Int, val height: Int)
internal data class CachedHeight(
    val layout: String, val pixels: Int, val pages: List<Int> = emptyList(), val width: Int? = null,
    val cards: Map<Int, CardSize> = emptyMap()
)

internal data class MessageBody(
    val text: String, val extensions: Map<String, MessageExtension>,
    val display: CachedDisplay? = null, val height: CachedHeight? = null
) {
    // 历史分页释放正文时一并释放，避免在消息索引里常驻整段文本。
    val promptFilter = PromptFilter()
    val variableUsage by lazy { text.variableUsage() }
}

internal interface MessagePage {
    val loaded: Boolean
    fun body(id: Int): MessageBody
    suspend fun preload()
    fun release()
}

/** 消息 ID 在会话内唯一。多个分支共享同一段历史时，沿用相同的消息 ID。 */
internal data class ChatMessage(
    val id: Int,
    val parentId: Int,
    val fromUser: Boolean,
    private val content: MessageBody?,
    val interrupted: Boolean,
    val contentRevision: Int,
    val page: MessagePage?,
    val senderId: String?,
    val sentAt: String?,
    val pagedHidden: Boolean? = null
) {
    constructor(
        id: Int, parentId: Int, fromUser: Boolean, text: String,
        interrupted: Boolean = false, contentRevision: Int = 0,
        extensions: Map<String, MessageExtension> = emptyMap(), senderId: String? = null, sentAt: String? = null
    ) : this(id, parentId, fromUser, MessageBody(text, extensions), interrupted, contentRevision, null, senderId, sentAt)

    private val body get() = content ?: checkNotNull(page).body(id)
    val promptFilter get() = body.promptFilter
    val variableUsage get() = body.variableUsage
    val cachedDisplay get() = body.display
    val cachedHeight get() = body.height
    val text get() = body.text
    val extensions get() = body.extensions

    fun copy(
        text: String, id: Int = this.id, interrupted: Boolean = this.interrupted,
        contentRevision: Int = this.contentRevision, extensions: Map<String, MessageExtension> = this.extensions
    ) = ChatMessage(id, parentId, fromUser, text, interrupted, contentRevision, extensions, senderId, sentAt)

    fun copy(extensions: Map<String, MessageExtension>) = copy(text = text, extensions = extensions)

    private fun currentExtension(owner: String) = extensions[owner]?.takeIf { it.basedOnRevision == contentRevision }
    fun extension(owner: String) = currentExtension(owner)?.payload
    fun jsonExtension(owner: String) = currentExtension(owner)?.json
}

internal data class MessageExtension(val basedOnRevision: Int, val payload: String) {
    // 解析结果跟随不可变扩展，楼层写回时只替换发生变化的那一份。
    val json by lazy { Json.parseToJsonElement(payload).jsonObject }
}

internal const val TurnData = "host:turn-data"
internal fun blockPrefix(branch: Int) = "host:markdown:$branch:"

internal const val DiagnosticsOwner = "host:request-details"
internal const val StoppedReply = "host:stopped"
internal const val ReasoningOwner = "host:reasoning"

internal data class ReplyReasoning(val text: String, val seconds: Long) {
    fun extension(revision: Int) = MessageExtension(revision, "$seconds\n$text")
}

internal fun ChatMessage.reasoning(): ReplyReasoning? = extension(ReasoningOwner)?.let {
    ReplyReasoning(it.substringAfter('\n'), it.substringBefore('\n').toLong())
}
