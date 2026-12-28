package io.github.kineks0_0.luminaweave.domain.chat

internal data class MessageEdited(
    val chatId: Int,
    val messageId: Int,
    val contentRevision: Int,
    val extensionInvalidated: Boolean
)

/** 已启用的体验在订阅时登记自己的 ID，停用时取消订阅。事件不携带正文和其他体验的数据。 */
internal class MessageEvents {
    private val listeners = mutableMapOf<String, (MessageEdited) -> Unit>()

    fun subscribe(owner: String, listener: (MessageEdited) -> Unit): () -> Unit {
        listeners[owner] = listener
        // 更新插件时旧任务可能更晚结束，只注销它自己的监听器。
        return { if (listeners[owner] === listener) unsubscribe(owner) }
    }

    fun unsubscribe(owner: String) {
        listeners.remove(owner)
    }

    fun edited(chatId: Int, before: ChatMessage, after: ChatMessage) {
        for ((owner, listener) in listeners.toMap()) {
            val invalidated = before.extension(owner) != null && after.extension(owner) == null
            val event = MessageEdited(chatId, after.id, after.contentRevision, invalidated)
            // 正文已提交，单个订阅者失败不影响其他订阅者。
            val _ = runCatching { listener(event) }
        }
    }
}
