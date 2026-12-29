package io.github.kineks0_0.luminaweave.data.local.conversation

import io.github.kineks0_0.luminaweave.data.local.art.ArtRecord
import io.github.kineks0_0.luminaweave.data.local.art.removeOwner
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.data.local.library.removeItem
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.blockPrefix
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.ConversationStore
import io.github.kineks0_0.luminaweave.domain.chat.MessageDeletion
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.tavernPageOwner
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import kotlinx.coroutines.Deferred
import kotlinx.serialization.json.*

internal class RoomConversationStore(private val writer: StorageWriter) : ConversationStore {
    override fun request(chat: Int, snapshot: RequestSnapshot) {
        writer.writeTransaction {
            val dao = conversations()
            dao.deleteRequestPartByChat(chat)
            snapshot.scope?.let {
                dao.putRequestScope(RequestScopeRow(chat, it.branch, it.preset, it.endpoint, it.modelKey))
            }
            snapshot.parts.forEachIndexed { index, part ->
                val origins = buildJsonObject {
                    part.origins.forEach { (offset, source) -> put(offset.toString(), source) }
                }
                dao.insertRequestPart(RequestPartRow(chat, index, snapshot.node, snapshot.sentAt, part.role, part.text, part.source, part.speaker, origins.toString(), part.purpose.name))
            }
        }
    }

    override fun rename(chat: Int, title: String) = writer.enqueue { conversations().updateChatTitle(title, chat) }

    override fun clearPersona(use: PersonaUse) = writer.enqueue {
        library().deletePersonaUseByChatAndBranchAndNode(use.chat, use.branch, use.node)
    }

    override suspend fun edit(chat: Int, message: ChatMessage, invalidate: Map<Int, List<Int>>) = writer.commit {
        for ((branch, versions) in invalidate) conversations().invalidateSummaries(chat, branch, versions)
        // 旧扩展仍保存原版本号，正文和版本一起提交后自动失效。
        renders().forget(chat, message.id)
        frames().deleteWebFrameByChatAndMessage(chat, message.id)
        conversations().updateMessageBody(message.text, message.contentRevision, message.interrupted, chat, message.id)
        for ((owner, data) in message.extensions) {
            conversations().putMessageExtension(MessageExtensionRow(chat, message.id, owner, data.basedOnRevision, data.payload))
        }
    }

    override suspend fun saveExtension(chat: Int, message: Int, owner: String, data: MessageExtension, globals: String?) = writer.commit {
        if (globals != null) plugins().putTavernScope(TavernScopeRow("global", globals))
        conversations().insertMessageExtension(owner, data.payload, chat, message, data.basedOnRevision)
    }

    override fun select(chat: Int, id: Int, node: Int, visited: Long) {
        writer.writeTransaction {
            conversations().updateChatActive(id, node, chat)
            conversations().updateBranchVisited(visited, node, chat, id)
        }
    }

    override fun draft(chat: Int, id: Int, text: String, data: String?) = writer.enqueue {
        conversations().updateBranchDraft(storedDraft(text, data), chat, id)
    }

    override fun stopWaiting(chat: Int, branch: Int, tip: Int) =
        writer.enqueue { conversations().stopWaiting(chat, branch, tip) }

    override fun blockState(chat: Int, message: Int, owner: String, data: MessageExtension) = writer.enqueue {
        conversations().insertMessageExtension(owner, data.payload, chat, message, data.basedOnRevision)
    }

    override fun updateReply(chat: Int, message: ChatMessage) {
        if (message.interrupted || message.extensions.isEmpty()) {
            return writer.enqueue { conversations().updateReply(message.text, message.interrupted, chat, message.id) }
        }
        writer.writeTransaction {
            conversations().updateReply(message.text, message.interrupted, chat, message.id)
            for ((owner, value) in message.extensions) {
                conversations().putMessageExtension(MessageExtensionRow(chat, message.id, owner, value.basedOnRevision, value.payload))
            }
        }
    }

    override fun reject(chat: Int, branch: Branch, user: Int, restoreDraft: Boolean) {
        val parent = branch.messages.lastOrNull()?.id ?: 0
        val draft = storedDraft(branch.draft, branch.draftData)
        writer.writeTransaction {
            if (restoreDraft) conversations().setStatus(chat, "Draft")
            renders().forget(chat, user)
            conversations().deleteMessageByChatAndId(chat, user)
            conversations().updateBranchTip(parent, draft, chat, branch.id)
        }
    }

    override suspend fun saveSummaries(chat: Int, branch: Int, records: List<MemorySummary>) = writer.commit {
        for (record in records) insertSummary(chat, branch, record)
    }

    override fun saveBranch(
        chat: Int,
        branch: Branch,
        message: ChatMessage?,
        select: Boolean,
        clearDraftOf: Int?,
        clearPersona: PersonaUse?,
        inherited: Map<PersonaUse, String>,
        copyHistory: Boolean,
        additions: List<ChatMessage>
    ): Deferred<Boolean> {
        // 入队前读取可变状态，避免后台执行时读到下一次编辑的草稿或分支末尾。
        val tip = branch.messages.lastOrNull()?.id ?: 0
        val draft = storedDraft(branch.draft, branch.draftData)
        val waiting = branch.awaitingFirstChunk
        val visited = branch.visited
        val position = branch.position
        val opening = branch.opening
        val memoryVersion = branch.memoryVersion
        val previousMemoryVersion = branch.previousMemoryVersion
        val summaries = if (copyHistory) branch.summaries.toList() else emptyList()
        val owner = tavernPageOwner(branch.id)
        val prefix = blockPrefix(branch.id)
        val changes = if (copyHistory) branch.messages.flatMap { node ->
            node.extensions.mapNotNull { (key, data) ->
                if (key == owner || key.startsWith(prefix)) MessageExtensionRow(chat, node.id, key, data.basedOnRevision, data.payload)
                else null
            }
        } else emptyList()
        return writer.enqueueTransaction {
            val dao = conversations()
            // 停止后立即续发或上一条回复写入失败时，内存中的父节点可能还未落盘。
            val parent = (additions.firstOrNull() ?: message)?.parentId ?: tip
            if (parent != 0) check(dao.hasMessage(chat, parent)) { "父消息未保存" }
            if (additions.isNotEmpty() || message != null && (message.fromUser || message.interrupted)) dao.setStatus(chat, "Saved")
            for (row in additions) saveMessage(chat, row)
            if (message != null) saveMessage(chat, message)
            dao.putBranch(BranchRow(chat, branch.id, tip, draft, waiting, visited, opening, position,
                memoryVersion, previousMemoryVersion))
            if (select) dao.activateBranch(branch.id, chat)
            for (summary in summaries) insertSummary(chat, branch.id, summary)
            for (change in changes) dao.addMissingMessageExtension(change)
            if (clearDraftOf != null) dao.clearDraft(chat, clearDraftOf)
            if (clearPersona != null) library().deletePersonaUseByChatAndBranchAndNode(chat, clearPersona.branch, clearPersona.node)
            for ((use, persona) in inherited) {
                library().insertPersonaUse(PersonaUseRow(chat, branch.id, use.node, persona))
            }
        }
    }
}

private suspend fun ChatDatabase.insertSummary(chat: Int, branch: Int, summary: MemorySummary) {
    conversations().insertChatSummary(ChatSummaryRow(chat, branch, summary.version, summary.at,
        summary.covered, summary.baseVersion, summary.text, summary.stale, summary.details))
}

internal suspend fun ChatStore.deleteMessages(
    chat: Int, change: MessageDeletion, artwork: List<ArtRecord>, memories: List<MemoryRow>, progress: List<NativeRow>
) =
    writer.commit {
        val dao = conversations()
        val branch = change.branch
        check(dao.rewritePath(chat, branch, change.oldTip, change.tip, change.position, change.opening) == 1)
        dao.updateChatActive(branch, change.position, chat)
        dao.deleteSummariesAfter(chat, branch, change.prefix)
        for (record in change.summaries) insertSummary(chat, branch, record)
        if (memories.isNotEmpty()) nativeData().saveOperations(memories)
        for (row in progress) nativeData().put(row)
        if (change.clearRequest) {
            dao.deleteRequestPartByChat(chat)
            dao.deleteRequestScopeByChat(chat)
        }
        for (row in change.copies.values) saveMessage(chat, row)
        for ((use, persona) in change.personas) {
            if (persona == null) library().deletePersonaUseByChatAndBranchAndNode(chat, branch, use.node)
            else library().insertPersonaUse(PersonaUseRow(chat, branch, use.node, persona))
        }
        for (row in artwork) art().put(row)
        for (id in change.orphans) {
            dao.deleteExtensions(chat, id)
            dao.deleteMessageByChatAndId(chat, id)
            frames().deleteWebFrameByChatAndMessage(chat, id)
            renders().forget(chat, id)
        }
        val removed = change.orphans.chunked(500).sumOf { art().removeReplyArt(chat.toString(), it) }
        if (removed > 0) art().clearUnusedImages()
        // 记忆与插件进度按消息 ID 关联，重启后也不能复用已删除的编号。
        nativeData().put(NativeRow(chat, "host:chat", "nextMessageId", change.nextId.toString()))
    }

internal suspend fun ChatStore.deleteSelection(
    chats: List<Int>, roles: List<LibraryItem>, replacement: LibraryItem?, choosingRole: Boolean
) = writer.commit {
    if (choosingRole) settings().putPreference(PreferenceRow("choosingRole", 1))
    for (id in chats) removeChat(id)
    for (role in roles) removeItem(role, replacement)
}

private suspend fun ChatDatabase.removeChat(id: Int) {
    val dao = conversations()
    art().removeOwner("chat", id.toString())
    renders().forget(id)
    nativeData().deleteMemory(id)
    nativeData().deleteData(id)
    frames().deleteWebFrameByChat(id)
    dao.deleteMessageExtensionByChat(id)
    dao.deleteMessageByChat(id)
    dao.deleteBranchByChat(id)
    library().deletePersonaUseByChat(id)
    models().deleteModelUseByChat(id)
    presets().deletePresetUseByChat(id)
    dao.deleteRequestPartByChat(id)
    dao.deleteRequestScopeByChat(id)
    library().deleteChatBookByChat(id)
    dao.deleteChatSummaryByChat(id)
    plugins().deleteChatPluginByChat(id)
    plugins().deletePluginViewByChat(id)
    dao.deleteChatById(id)
}

private class InitialBranch(val id: Int, val messages: List<ChatMessage>, val opening: Int)

private class Initial(
    val id: Int, val role: Role, val title: String, val time: String, val active: Int,
    val status: String, val paths: List<InitialBranch>, val persona: String?, val model: String?, val preset: PromptPreset
)

private fun initial(chat: Conversation) = Initial(
    chat.id, chat.role, chat.storedTitle, chat.time, chat.active.id, chat.status.name,
    chat.branches.map { InitialBranch(it.id, it.messages.toList(), it.opening) },
    chat.library.personas[PersonaUse(chat.id)], chat.library.models[chat.id], chat.preset
)

private suspend fun ChatDatabase.insertChat(chat: Initial) {
    conversations().insertChat(chat.id, chat.role.id, chat.title, chat.time, chat.active, chat.status)
    if (chat.persona != null) library().insertPersonaUse(PersonaUseRow(chat.id, 0, 0, chat.persona))
    if (chat.model != null) models().insertModelUse(ModelUseRow(chat.id, chat.model))
    presets().insertPresetUse(PresetUseRow(chat.id, chat.preset.id))
    val saved = mutableSetOf<Int>()
    for (branch in chat.paths) {
        conversations().insertBranch(BranchRow(chat.id, branch.id, branch.messages.lastOrNull()?.id ?: 0, "", false, 0, branch.opening, 0))
        // 从分支末端回溯，遇到已写入的节点时，整段共同前文都已保存。
        for (message in branch.messages.asReversed()) {
            if (!saved.add(message.id)) break
            saveMessage(chat.id, message)
        }
    }
}

internal fun ChatStore.insert(chats: List<Conversation>) {
    val rows = chats.map(::initial)
    writer.writeTransaction {
        // 每次插入递增 recent，倒序写入才能让列表首项仍是最近打开的会话。
        for (row in rows.asReversed()) insertChat(row)
    }
}

internal fun ChatStore.refreshDefaults(id: Int, preset: String, model: String?, persona: String?) {
    writer.writeTransaction {
        presets().putPresetUse(PresetUseRow(id, preset))
        if (model == null) models().deleteModelUseByChat(id)
        else models().putModelUse(ModelUseRow(id, model))
        if (persona == null) library().deletePersonaUseByChatAndBranchAndNode(id, 0, 0)
        else library().putPersonaUse(PersonaUseRow(id, 0, 0, persona))
    }
}

internal fun ChatStore.open(id: Int, time: String) = writer.enqueue { conversations().updateChatRecent(time, id) }

private suspend fun ChatDatabase.saveMessage(chat: Int, message: ChatMessage) {
    conversations().addMissingMessage(MessageRow(chat, message.id, message.parentId, message.fromUser, message.text, message.interrupted, message.contentRevision,
        message.senderId.orEmpty(), message.sentAt))
    for ((owner, value) in message.extensions) {
        conversations().addMissingMessageExtension(MessageExtensionRow(chat, message.id, owner, value.basedOnRevision, value.payload))
    }
}
