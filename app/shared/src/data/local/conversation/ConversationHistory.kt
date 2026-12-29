package io.github.kineks0_0.luminaweave.data.local.conversation

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.kineks0_0.luminaweave.data.local.art.ArtRecord
import io.github.kineks0_0.luminaweave.data.local.database.BranchRow
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.chat.HistoryPageSize
import io.github.kineks0_0.luminaweave.domain.chat.CachedDisplay
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.chat.MessageBody
import io.github.kineks0_0.luminaweave.domain.chat.MessagePage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

internal suspend fun ConversationDao.readChats(previews: List<ChatPreview>, library: LibraryData, previousVersion: Int): List<SavedChat> {
    val chats = mutableListOf<SavedChat>()
    val branches = allBranches().groupBy { it.chat }
    for (entry in previews) {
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
            paths = if (full) readBranches(id, paths, role, library.takeIf { previousVersion < 4 }, row.active, row.node)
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

internal suspend fun ChatStore.history(chatId: Int, role: Role, active: Int? = null, node: Int = 0): ConversationHistory? = writer.awaitResult {
    with(conversations()) {
        ConversationHistory(readBranches(chatId, branches(chatId), role, active = active, node = node), readLastRequest(chatId))
    }
}

internal val chatChildTables: Array<out String> = arrayOf(
    "branch", "message", "message_extension", "chat_summary", "request_scope", "request_part", "chat_book",
    "persona_use", "model_use", "preset_use", "chat_plugin", "plugin_view", "memory_operation", "native_data"
)

internal class CopiedChat(val chat: SavedChat, val settings: List<NativeRow>, val operations: List<MemoryRow>)

internal suspend fun ChatStore.copyChat(
    source: Conversation, id: Int, title: String, time: String, artwork: List<ArtRecord>
): CopiedChat? {
    val active = source.active.id
    val node = source.historyPosition
    val role = source.role
    return writer.awaitResult {
        useWriterConnection { db ->
            db.immediateTransaction {
                val dao = conversations()
                dao.insertChat(id, role.id, title, time, active, ChatStatus.Saved.name)
                if (node != 0) dao.updateChatActive(active, node, id)
                // 会话内的分支和消息 ID 保持不变，只替换所属会话。正文留在数据库内按页读取。
                for (table in chatChildTables) {
                    val fields = db.usePrepared("SELECT * FROM $table LIMIT 0") { rows ->
                        (0 until rows.getColumnCount()).joinToString { index ->
                            val name = rows.getColumnName(index)
                            if (name == "chat") "?" else "`$name`"
                        }
                    }
                    db.usePrepared("INSERT INTO $table SELECT $fields FROM $table WHERE chat=?") {
                        it.bindLong(1, id.toLong())
                        it.bindLong(2, source.id.toLong())
                        it.step()
                    }
                }
                for (row in artwork) art().put(row)
                val paths = dao.readBranches(id, dao.branches(id), role, active = active, node = node)
                val chat = SavedChat(id, role, title, time, paths, active, node, dao.readLastRequest(id), null, ChatStatus.Saved)
                CopiedChat(chat, nativeData().settings(id), nativeData().operations(id))
            }
        }
    }
}

internal class MessagePageRow(
    val id: Int, val body: String, val signature: String?, val output: String?, val markdown: Boolean?,
    val layout: String?, val height: String?
) {
    fun cachedHeight(): CachedHeight? {
        if (layout == null || height == null) return null
        // 正文保存宽x高，后接各卡片的起始位置和宽高。旧记录只有高度。
        if (',' !in height) {
            val body = height.substringBefore(';')
            val pixels = body.substringAfter('x').toIntOrNull() ?: return null
            val cards = if (';' !in height) emptyMap() else height.substringAfter(';').split(';').associate {
                val offset = it.substringBefore(':').toIntOrNull() ?: return null
                val width = it.substringAfter(':').substringBefore('x').toIntOrNull() ?: return null
                val cardHeight = it.substringAfter('x').toIntOrNull() ?: return null
                offset to CardSize(width, cardHeight)
            }
            return CachedHeight(layout, pixels, width = body.substringBefore('x', "").toIntOrNull(), cards = cards)
        }
        // 首项是整条回复高度，内嵌网页按出现顺序追加各页高度。
        val values = height.split(',').map { it.toIntOrNull() ?: return null }
        return CachedHeight(layout, values.first(), values.drop(1))
    }
}

private class HistoryPage(
    private val dao: ConversationDao, private val chat: Int, private val ids: List<Int>
) : MessagePage {
    @Volatile private var bodies: Map<Int, MessageBody>? = null

    private val loading = Mutex()
    override val loaded get() = bodies != null

    private suspend fun read(ids: List<Int>): Map<Int, MessageBody> {
        val extensions = dao.pageExtensions(chat, ids).groupBy { it.message }
        return dao.page(chat, ids).associate { row ->
            val display = if (row.signature != null && row.output != null && row.markdown != null)
                CachedDisplay(row.signature, row.output, row.markdown) else null
            row.id to MessageBody(row.body, extensions[row.id].orEmpty().associate {
                it.owner to MessageExtension(it.revision, it.payload)
            }, display, row.cachedHeight())
        }
    }

    private suspend fun load(): Map<Int, MessageBody> = loading.withLock {
        bodies ?: read(ids).also { bodies = it }
    }

    suspend fun preloadBatch(pages: List<HistoryPage>) {
        // 批量查询与单页滚动共用同一把锁。先释放本批锁，再等待其他调用正在读取的页。
        val owned = pages.filter { it.loading.tryLock() }
        try {
            val missing = owned.filterNot { it.loaded }
            if (missing.isNotEmpty()) {
                val data = read(missing.flatMap { it.ids })
                for (page in missing) page.bodies = data
            }
        } finally {
            owned.forEach { it.loading.unlock() }
        }
        for (page in pages) if (!page.loaded) page.preload()
    }

    override suspend fun preload() {
        if (!loaded) withContext(Dispatchers.IO) { load() }
    }

    suspend fun loadInitial() { load() }
    override fun release() { bodies = null }

    // 同步的插件与导出接口也可以访问尚未滚动到的节点。
    override fun body(id: Int): MessageBody {
        // 同步等待时不能处理调用线程上排队的酒馆事件，否则会重入剧情状态计算。
        return (bodies ?: CoroutineScope(Dispatchers.IO).future { load() }.get()).getValue(id)
    }
}

// 酒馆变量和脚本读取当前路径的完整历史。合并查询，避免同步接口逐页等待。
internal suspend fun preloadTavernHistory(path: List<ChatMessage>) {
    val pages = path.mapNotNullTo(linkedSetOf()) { it.page?.takeUnless { page -> page.loaded } }
    for (batch in pages.filterIsInstance<HistoryPage>().chunked(900 / HistoryPageSize)) batch.first().preloadBatch(batch)
    for (page in pages) if (page !is HistoryPage) page.preload()
}

internal suspend fun Conversation.prepareTavernHistory() = prepareStory(::preloadTavernHistory)

private fun MessageNode.message(page: MessagePage) =
    ChatMessage(id, parent, fromUser, null, interrupted, revision, page, sender, sentAt, hidden)

// 普通单分支按主键倒序即可还原。导入记录的 ID 可能乱序，仍以父节点为准。
private suspend fun ConversationDao.linearPath(
    chat: Int, tip: Int, nodes: List<MessageNode>
): List<ChatMessage>? {
    var expected = tip
    for (row in nodes) {
        if (row.id != expected) return null
        expected = row.parent
    }
    if (expected != 0) return null
    val path = ArrayList<ChatMessage>(nodes.size)
    for (start in nodes.indices step HistoryPageSize) {
        val group = nodes.subList(start, minOf(start + HistoryPageSize, nodes.size))
        val page = HistoryPage(this, chat, group.map { it.id })
        if (start == 0) page.loadInitial()
        for (row in group) path.add(row.message(page))
    }
    return path.asReversed()
}

private suspend fun ConversationDao.indexMessages(
    chat: Int, rows: List<BranchRow>, active: Int, node: Int, nodes: List<MessageNode>
): MutableMap<Int, ChatMessage> {
    val index = nodes.associateBy { it.id }
    val messages = mutableMapOf<Int, ChatMessage>()
    val start = if (node == 0) rows.first { it.id == active }.tip else node
    // 先划分当前路径，分叉共享已索引的父节点。
    for (tip in listOf(start) + rows.map { it.tip }) {
        var cursor = tip
        while (cursor > 0 && cursor !in messages) {
            val ids = mutableListOf<Int>()
            while (cursor > 0 && cursor !in messages && ids.size < HistoryPageSize) {
                ids.add(cursor)
                cursor = index.getValue(cursor).parent
            }
            val page = HistoryPage(this, chat, ids)
            if (ids.first() == start) page.loadInitial()
            for (id in ids) {
                val row = index.getValue(id)
                messages[id] = row.message(page)
            }
        }
    }
    return messages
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

// 带附件的草稿和正文在同一次分支写入中保存，旧版纯文本仍可直接读取。
private const val DraftPrefix = "\u001eLW:"

internal fun storedDraft(text: String, data: String?) =
    if (data == null && !text.startsWith(DraftPrefix)) text
    else DraftPrefix + buildJsonObject {
        put("text", text)
        data?.let { put("data", it) }
    }

private fun BranchRow.branch(path: List<ChatMessage>, opening: Int = this.opening): Branch {
    val result = Branch(id, path, draft, waiting, visited, opening, position)
    result.memoryVersion = memoryVersion
    result.previousMemoryVersion = previousMemoryVersion
    if (draft.startsWith(DraftPrefix)) {
        val parts = runCatching {
            Json.parseToJsonElement(draft.removePrefix(DraftPrefix)) as JsonObject
        }.getOrNull()
        val text = parts?.get("text") as? JsonPrimitive ?: return result
        result.draft = text.content
        result.draftData = (parts["data"] as? JsonPrimitive)?.content
    }
    return result
}

/** 分支只保存末条消息的 ID。沿父节点回到起点，再反转为阅读顺序，共同历史只读一次。 */
private suspend fun ConversationDao.readBranches(
    chatId: Int, rows: List<BranchRow>, role: Role, library: LibraryData? = null,
    active: Int? = null, node: Int = 0
): List<Branch> {
    val messages = if (library == null && active != null) {
        val nodes = nodes(chatId)
        if (rows.size == 1 && node == 0) {
            val row = rows.single()
            linearPath(chatId, row.tip, nodes)?.let { path ->
                return withSummaries(chatId, listOf(row.branch(path)))
            }
        }
        indexMessages(chatId, rows, active, node, nodes)
    } else readMessages(chatId)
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
    return withSummaries(chatId, branches)
}

private suspend fun ConversationDao.withSummaries(chatId: Int, branches: List<Branch>): List<Branch> {
    val byId = branches.associateBy { it.id }
    for (row in summaries(chatId)) byId.getValue(row.branch).summaries.add(MemorySummary(
        row.version, row.atCount, row.covered,
        row.baseVersion, row.body, row.stale).withDetails(row.details))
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
