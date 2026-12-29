package io.github.kineks0_0.luminaweave.data.local.conversation

import androidx.room.*
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernMessageOwner

@Dao
internal interface ConversationDao {
    @Query("SELECT * FROM request_part WHERE chat=:chat ORDER BY position")
    suspend fun requestParts(chat: Int): List<RequestPartRow>

    @Query("SELECT * FROM request_scope WHERE chat=:chat")
    suspend fun requestScope(chat: Int): RequestScopeRow?

    @Query("""SELECT c.id, substr(m.body, 1, 120) AS preview
        FROM chat c LEFT JOIN library l ON l.id=c.role
        LEFT JOIN branch b ON b.chat=c.id AND b.id=c.active
        LEFT JOIN message m ON m.chat=c.id AND m.id=CASE WHEN c.node=0 THEN b.tip ELSE c.node END
        WHERE c.status='Saved' AND (:role IS NULL OR c.role=:role)
        AND (:query='' OR instr(lower(c.title), lower(:query))>0 OR instr(lower(l.title), lower(:query))>0)
        ORDER BY c.recent DESC, c.id DESC LIMIT :limit""")
    fun sessions(query: String, role: String?, limit: Int): kotlinx.coroutines.flow.Flow<List<SessionPreview>>

    @Query("""SELECT c.*, substr(m.body, 1, 120) AS preview
        FROM chat c LEFT JOIN branch b ON b.chat=c.id AND b.id=c.active
        LEFT JOIN message m ON m.chat=c.id AND m.id=CASE WHEN c.node=0 THEN b.tip ELSE c.node END
            AND c.id IN (SELECT id FROM chat ORDER BY status='Hidden', recent DESC, id DESC LIMIT 30)
        ORDER BY c.status='Hidden', c.recent DESC, c.id DESC""")
    suspend fun chats(): List<ChatPreview>

    @Query("""SELECT m.id,m.parent,m.fromUser,m.interrupted,m.revision,m.sender,m.sentAt,
        json_type(e.payload, '$.is_hidden') IS 'true' AS hidden
        FROM message m LEFT JOIN message_extension e ON e.chat=m.chat AND e.message=m.id
            AND e.owner='$TavernMessageOwner' AND e.revision=m.revision
        WHERE m.chat=:chat ORDER BY m.id DESC""")
    suspend fun nodes(chat: Int): List<MessageNode>

    @Query("""SELECT m.id, m.body, r.signature, r.output, r.markdown, h.signature AS layout, h.output AS height
        FROM message m LEFT JOIN render_cache r ON r.chat=m.chat AND r.message=m.id AND r.stage='regex'
        LEFT JOIN render_cache h ON h.chat=m.chat AND h.message=m.id AND h.stage='height'
        WHERE m.chat=:chat AND m.id IN (:ids)""")
    suspend fun page(chat: Int, ids: List<Int>): List<MessagePageRow>

    @Query("SELECT * FROM message_extension WHERE chat=:chat AND message IN (:ids)")
    suspend fun pageExtensions(chat: Int, ids: List<Int>): List<MessageExtensionRow>

    @Query("SELECT * FROM message_extension WHERE chat=:chat")
    suspend fun extensions(chat: Int): List<MessageExtensionRow>

    @Query("SELECT * FROM message WHERE chat=:chat")
    suspend fun messages(chat: Int): List<MessageRow>

    @Query("SELECT EXISTS(SELECT 1 FROM message WHERE chat=:chat AND id=:id)")
    suspend fun hasMessage(chat: Int, id: Int): Boolean

    @Query("SELECT * FROM branch ORDER BY chat, id")
    suspend fun allBranches(): List<BranchRow>

    @Query("SELECT * FROM branch WHERE chat=:chat ORDER BY id")
    suspend fun branches(chat: Int): List<BranchRow>

    @Query("SELECT * FROM chat_summary WHERE chat=:chat ORDER BY branch,version")
    suspend fun summaries(chat: Int): List<ChatSummaryRow>

    @Query("UPDATE chat_summary SET stale=1 WHERE chat=:chat AND branch=:branch AND version IN (:versions)")
    suspend fun invalidateSummaries(chat: Int, branch: Int, versions: List<Int>)

    @Query("UPDATE message SET sender=:sender WHERE chat=:chat AND id=:id")
    suspend fun updateMessageSender(sender: String?, chat: Int, id: Int)

    @Query("UPDATE branch SET opening=:opening WHERE chat=:chat AND id=:id")
    suspend fun updateBranchOpening(opening: Int, chat: Int, id: Int)

    @Query("DELETE FROM request_part WHERE chat=:chat")
    suspend fun deleteRequestPartByChat(chat: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRequestScope(row: RequestScopeRow)

    @Insert
    suspend fun insertRequestPart(row: RequestPartRow)

    @Query("UPDATE branch SET opening=-1 WHERE chat IN (SELECT id FROM chat WHERE role=:role)")
    suspend fun clearRoleOpenings(role: String)

    @Query("UPDATE chat SET role=:role WHERE role=:oldRole")
    suspend fun updateChatRole(role: String, oldRole: String)

    @Query("UPDATE message SET sender='' WHERE sender=:sender")
    suspend fun clearSender(sender: String?)

    @Query("UPDATE chat SET title=:title WHERE id=:id")
    suspend fun updateChatTitle(title: String, id: Int)

    @Query("UPDATE message SET body=:body, revision=:revision, interrupted=:interrupted WHERE chat=:chat AND id=:id")
    suspend fun updateMessageBody(body: String, revision: Int, interrupted: Boolean, chat: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMessageExtension(row: MessageExtensionRow)

    @Query("""INSERT OR REPLACE INTO message_extension SELECT chat,id,:owner,revision,:payload FROM message WHERE
        chat=:chat AND id=:message AND revision=:revision""")
    suspend fun insertMessageExtension(owner: String, payload: String, chat: Int, message: Int, revision: Int)

    @Query("DELETE FROM message_extension WHERE chat=:chat AND message=:message")
    suspend fun deleteExtensions(chat: Int, message: Int)

    @Query("""UPDATE branch SET tip=:tip, position=:position, opening=:opening, waiting=0
        WHERE chat=:chat AND id=:branch AND tip=:oldTip""")
    suspend fun rewritePath(chat: Int, branch: Int, oldTip: Int, tip: Int, position: Int, opening: Int): Int

    @Query("DELETE FROM chat_summary WHERE chat=:chat AND branch=:branch AND atCount>:prefix")
    suspend fun deleteSummariesAfter(chat: Int, branch: Int, prefix: Int)

    @Query("DELETE FROM message_extension WHERE chat=:chat")
    suspend fun deleteMessageExtensionByChat(chat: Int)

    @Query("DELETE FROM message WHERE chat=:chat")
    suspend fun deleteMessageByChat(chat: Int)

    @Query("DELETE FROM branch WHERE chat=:chat")
    suspend fun deleteBranchByChat(chat: Int)

    @Query("DELETE FROM request_scope WHERE chat=:chat")
    suspend fun deleteRequestScopeByChat(chat: Int)

    @Query("DELETE FROM chat_summary WHERE chat=:chat")
    suspend fun deleteChatSummaryByChat(chat: Int)

    @Query("DELETE FROM chat WHERE id=:id")
    suspend fun deleteChatById(id: Int)

    @Query("INSERT INTO chat VALUES(:id,:role,:title,:time,(SELECT coalesce(max(recent),0)+1 FROM chat),:active,0,:status)")
    suspend fun insertChat(id: Int, role: String, title: String, time: String, active: Int, status: String)

    @Query("UPDATE chat SET status=:status WHERE id=:id")
    suspend fun setStatus(id: Int, status: String)

    @Insert
    suspend fun insertBranch(row: BranchRow)

    @Query("UPDATE chat SET recent=(SELECT max(recent)+1 FROM chat), time=:time WHERE id=:id")
    suspend fun updateChatRecent(time: String, id: Int)

    @Query("UPDATE chat SET active=:active, node=:node WHERE id=:id")
    suspend fun updateChatActive(active: Int, node: Int, id: Int)

    @Query("UPDATE branch SET visited=:visited,position=:position WHERE chat=:chat AND id=:id")
    suspend fun updateBranchVisited(visited: Long, position: Int, chat: Int, id: Int)

    @Query("UPDATE branch SET draft=:draft WHERE chat=:chat AND id=:id")
    suspend fun updateBranchDraft(draft: String, chat: Int, id: Int)

    @Query("UPDATE branch SET waiting=0 WHERE chat=:chat AND id=:id AND tip=:tip")
    suspend fun stopWaiting(chat: Int, id: Int, tip: Int)

    @Query("UPDATE message SET body=:body, interrupted=:interrupted WHERE chat=:chat AND id=:id")
    suspend fun updateReply(body: String, interrupted: Boolean, chat: Int, id: Int)

    @Query("DELETE FROM message WHERE chat=:chat AND id=:id")
    suspend fun deleteMessageByChatAndId(chat: Int, id: Int)

    @Query("UPDATE branch SET tip=:tip,draft=:draft,waiting=0 WHERE chat=:chat AND id=:id")
    suspend fun updateBranchTip(tip: Int, draft: String, chat: Int, id: Int)

    @Insert
    suspend fun insertChatSummary(row: ChatSummaryRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBranch(row: BranchRow)

    @Query("UPDATE chat SET active=:active, node=0 WHERE id=:id")
    suspend fun activateBranch(active: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingMessageExtension(row: MessageExtensionRow)

    @Query("UPDATE branch SET draft='' WHERE chat=:chat AND id=:id")
    suspend fun clearDraft(chat: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingMessage(row: MessageRow)
}

internal class MessageNode(
    val id: Int, val parent: Int, val fromUser: Boolean, val interrupted: Boolean,
    val revision: Int, val sender: String?, val sentAt: String?, val hidden: Boolean
)

internal data class SessionPreview(val id: Int, val preview: String?)

internal class ChatPreview(@Embedded val chat: ChatRow, val preview: String?)
