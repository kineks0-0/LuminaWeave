package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import kotlinx.coroutines.Deferred

/** 会话运行时只提交变更，数据库的打开、恢复和关闭由应用管理。 */
internal interface ConversationStore {
    fun select(chat: Int, id: Int, node: Int, visited: Long)
    fun rename(chat: Int, title: String)
    suspend fun edit(chat: Int, message: ChatMessage, invalidate: Map<Int, List<Int>>): Boolean
    suspend fun saveExtension(chat: Int, message: Int, owner: String, data: MessageExtension, globals: String? = null): Boolean
    fun clearPersona(use: PersonaUse)
    fun draft(chat: Int, id: Int, text: String, data: String? = null)
    fun blockState(chat: Int, message: Int, owner: String, data: MessageExtension)
    fun request(chat: Int, snapshot: RequestSnapshot)
    suspend fun saveSummary(chat: Int, branch: Int, summary: MemorySummary) = saveSummaries(chat, branch, listOf(summary))
    suspend fun saveSummaries(chat: Int, branch: Int, records: List<MemorySummary>): Boolean
    suspend fun deleteReply(chat: Int, branch: Int, reply: ChatMessage, nextId: Int, versions: List<Int>): Boolean
    fun updateReply(chat: Int, message: ChatMessage)
    fun stopWaiting(chat: Int, branch: Int, tip: Int)
    fun reject(chat: Int, branch: Branch, user: Int, restoreDraft: Boolean)

    fun saveBranch(
        chat: Int,
        branch: Branch,
        message: ChatMessage?,
        select: Boolean = false,
        clearDraftOf: Int? = null,
        clearPersona: PersonaUse? = null,
        inherited: Map<PersonaUse, String> = emptyMap(),
        copyHistory: Boolean = false,
        additions: List<ChatMessage> = emptyList()
    ): Deferred<Boolean>
}
