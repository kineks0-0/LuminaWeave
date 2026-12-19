package io.github.kineks0_0.luminaweave.domain.chat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// FurryBar 不含时区，保留消息产生时的本地时间。
internal fun messageTime() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())

/** 消息 ID 在会话内唯一。多个分支共享同一段历史时，沿用相同的消息 ID。 */
internal data class ChatMessage(
    val id: Int,
    val parentId: Int,
    val fromUser: Boolean,
    val text: String,
    val interrupted: Boolean = false,
    val contentRevision: Int = 0,
    val extensions: Map<String, MessageExtension> = emptyMap(),
    val senderId: String? = null,
    val sentAt: String? = null
) {
    fun extension(owner: String): String? =
        extensions[owner]?.takeIf { it.basedOnRevision == contentRevision }?.payload
}

internal data class MessageExtension(val basedOnRevision: Int, val payload: String)

internal const val DiagnosticsOwner = "host:request-details"
internal const val ReasoningOwner = "host:reasoning"

internal data class ReplyReasoning(val text: String, val seconds: Long) {
    fun extension(revision: Int) = MessageExtension(revision, "$seconds\n$text")
}

internal fun ChatMessage.reasoning(): ReplyReasoning? = extension(ReasoningOwner)?.let {
    ReplyReasoning(it.substringAfter('\n'), it.substringBefore('\n').toLong())
}
