package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import kotlinx.serialization.json.*

internal class SavedChat(
    val id: Int,
    val role: Role,
    val title: String,
    val time: String,
    val paths: List<Branch>,
    val selectedBranchId: Int,
    val node: Int,
    val lastRequest: RequestSnapshot?,
    val pendingPreview: String?,
    val status: ChatStatus
)

internal class ConversationHistory(val paths: List<Branch>, val lastRequest: RequestSnapshot?)

internal suspend fun ConversationDao.readChats(library: LibraryData, previousVersion: Int): List<SavedChat> {
    val chats = mutableListOf<SavedChat>()
    val branches = allBranches().groupBy { it.chat }
    for (entry in chats()) {
        val row = entry.chat
        val id = row.id
        val role = library.role(row.role)
        // 早期版本需在首次恢复时回填每个分支的发言人和开场白。
        val full = chats.isEmpty() || previousVersion < 4
        val paths = branches.getValue(id)
        val chat = SavedChat(
            id = id, status = ChatStatus.valueOf(row.status),
            role = role,
            title = row.title,
            time = row.time,
            paths = if (full) readBranches(id, paths, role, library.takeIf { previousVersion < 4 })
                else paths.map { it.branch(emptyList()) },
            selectedBranchId = row.active,
            node = row.node,
            lastRequest = if (full) readLastRequest(id) else null,
            pendingPreview = if (full) null else entry.preview.orEmpty()
        )
        chats.add(chat)
    }
    return chats
}

internal suspend fun ChatStore.history(chatId: Int, role: Role): ConversationHistory? = writer.awaitResult {
    with(conversations()) {
        ConversationHistory(readBranches(chatId, branches(chatId), role), readLastRequest(chatId))
    }
}

private suspend fun ConversationDao.readMessages(chatId: Int): MutableMap<Int, ChatMessage> {
    val messages = mutableMapOf<Int, ChatMessage>()
    val extensions = mutableMapOf<Int, MutableMap<String, MessageExtension>>()
    for (row in extensions(chatId)) {
        val data = extensions.getOrPut(row.message) { mutableMapOf() }
        data[row.owner] = MessageExtension(row.revision, row.payload)
    }
    for (row in messages(chatId)) {
        val message = ChatMessage(
            id = row.id,
            parentId = row.parent,
            fromUser = row.fromUser,
            text = row.body,
            interrupted = row.interrupted,
            contentRevision = row.revision,
            extensions = extensions[row.id].orEmpty(),
            senderId = row.sender,
            sentAt = row.sentAt
        )
        messages[message.id] = message
    }
    return messages
}

private fun BranchRow.branch(path: List<ChatMessage>, opening: Int = this.opening) =
    Branch(id, path, draft, waiting, visited, opening, position)

/** 分支只保存末条消息的 ID。沿父节点回到起点，再反转为阅读顺序，共同历史只读一次。 */
private suspend fun ConversationDao.readBranches(
    chatId: Int, rows: List<BranchRow>, role: Role, library: LibraryData? = null
): List<Branch> {
    val messages = readMessages(chatId)
    val branches = mutableListOf<Branch>()
    for (row in rows) {
        val path = mutableListOf<ChatMessage>()
        var node = row.tip
        while (node != 0) {
            val message = messages.getValue(node)
            path.add(message)
            node = message.parentId
        }
        val id = row.id
        var opening = row.opening
        if (library != null) {
            val initial = library.personas[PersonaUse(chatId)]
            // 节点上的身份切换从下一条消息起生效。共同历史沿用原分支的发言人。
            var sender = library.personas[PersonaUse(chatId, id)] ?: initial
            for (i in path.indices.reversed()) {
                val message = path[i]
                if (message.fromUser && message.senderId == null) {
                    path[i] = message.copy(senderId = sender.orEmpty())
                    messages[message.id] = path[i]
                    updateMessageSender(sender.orEmpty(), chatId, message.id)
                }
                sender = library.personas[PersonaUse(chatId, id, message.id)] ?: sender
            }
            val first = path.lastOrNull()?.takeUnless { it.fromUser }
            if (opening == -2) {
                opening = role.openings.indices.firstOrNull { role.greeting(it, library.name(initial)) == first?.text } ?: -1
            } else if (opening >= 0 && first != null && first.contentRevision == 0 &&
                !role.matchesLegacyGreeting(opening, first.text)) {
                // 旧版只存序号。能确定卡上正文已改时，给原剧情留下独立入口。
                opening += role.openings.size
            }
            if (opening != row.opening) updateBranchOpening(opening, chatId, id)
        }
        branches.add(row.branch(path.asReversed(), opening))
    }
    val byId = branches.associateBy { it.id }
    for (row in summaries(chatId)) byId.getValue(row.branch).summaries.add(MemorySummary(
        row.version, row.atCount, row.covered,
        row.baseVersion, row.body))
    return branches
}

private suspend fun ConversationDao.readLastRequest(chatId: Int): RequestSnapshot? {
    val partsRows = requestParts(chatId)
    val first = partsRows.firstOrNull() ?: return null
    val parts = partsRows.map { part ->
        val origins = Json.parseToJsonElement(part.origins).jsonObject.entries.associate {
            it.key.toInt() to it.value.jsonPrimitive.content
        }
        PromptPart(part.role, part.body, part.source, part.speaker, origins, PromptPurpose.valueOf(part.purpose))
    }
    val scope = requestScope(chatId)?.let { RequestScope(it.branch, it.preset, it.endpoint, it.model) }
    return RequestSnapshot(first.node, first.sentAt, parts, scope)
}
