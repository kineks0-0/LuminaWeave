package io.github.kineks0_0.luminaweave.domain.chat

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.character.streamSimulatedReply
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.plugin.ChatFeatures
import io.github.kineks0_0.luminaweave.domain.plugin.OpenUILevel
import io.github.kineks0_0.luminaweave.domain.plugin.RecallTrace
import io.github.kineks0_0.luminaweave.domain.plugin.ReplyExtensions
import io.github.kineks0_0.luminaweave.domain.plugin.ReplyOutput
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernReplay
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernRow
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.cardEvents
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.needsStoryForDisplay
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.visibleIndices
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.supportsMvuAnalysis
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStopped
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.tavernPageOwner
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withVariableCommands
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withTavernEntries
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPlan
import io.github.kineks0_0.luminaweave.domain.prompt.LocalPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.ChatComponents
import io.github.kineks0_0.luminaweave.domain.summary.ConversationMemory
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.domain.summary.checkBudget
import io.github.kineks0_0.luminaweave.domain.summary.affectedBy
import io.github.kineks0_0.luminaweave.domain.prompt.ScanOptions
import io.github.kineks0_0.luminaweave.domain.prompt.BookEvents
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// 负游标用于回到无开场会话的首条消息之前准备分叉；对应的待生效身份使用独立哨兵，避免与消息 ID 1 冲突。
internal const val HistoryStart = -1
internal const val PendingHistoryStart = Int.MIN_VALUE

internal enum class ChatStatus { Draft, Saved, Hidden }

// 后台计算期间主线程可能切换分支。让路径和游标来自同一快照，避免旧结果被缓存到新位置。
internal fun <T> readChatSnapshot(read: () -> T): T {
    if (Snapshot.current.readOnly) return read()
    val snapshot = Snapshot.takeSnapshot()
    return try {
        snapshot.enter(read)
    } finally {
        snapshot.dispose()
    }
}

/** 单个会话的剧情路径和回复任务。用户切换分支后，回复仍写入发起请求的分支。 */
internal class Conversation(
    val id: Int,
    initialRole: Role,
    title: String,
    time: String,
    paths: List<Branch>,
    selectedBranchId: Int,
    private val store: ConversationStore?,
    private val client: ChatClient,
    val library: LibraryData,
    private val events: MessageEvents,
    node: Int = 0,
    lastRequest: RequestSnapshot? = null,
    private val experience: (Conversation) -> LocalPrompt? = { null },
    private val syncTavern: suspend (Conversation, Branch) -> Unit = { _, _ -> },
    features: (Conversation) -> ChatFeatures = { ChatFeatures() },
    val requestLog: () -> RequestLog? = { null },
    pendingPreview: String? = null,
    private val hasDraft: (String) -> Boolean = { false },
    status: ChatStatus = ChatStatus.Saved,
    val onReplyCompleted: (Conversation, Branch, ChatMessage, RequestSnapshot?) -> Unit = { _, _, _, _ -> },
    val trackModelTask: (Job) -> Unit = {},
    private val beginReply: (Conversation) -> ((Boolean) -> Unit)? = { null },
    val replyExtensions: ReplyExtensions? = null,
    nextId: Int = 1,
    private val prepareTavern: suspend (Conversation, Branch, List<PromptPart>) -> List<PromptPart> = { _, _, parts -> parts }
) {
    var status by mutableStateOf(status)
        private set
    var role by mutableStateOf(initialRole)
    var storedTitle by mutableStateOf(title)
        private set
    val title get() = storedTitle.ifBlank { role.title }
    private var titleJob: Job? = null
    var time by mutableStateOf(time)
    val branches = paths.toMutableStateList()
    var active by mutableStateOf(branches.first { it.id == selectedBranchId })
        private set
    val tree by derivedStateOf { BranchTree(branches, active) }
    val preset by derivedStateOf(structuralEqualityPolicy()) { library.preset(id) }
    val presetHelper by derivedStateOf(structuralEqualityPolicy()) { library.settingsFor(preset).tavernHelper }
    // 其他插件的设置变更不应重启正在运行的脚本会话。
    private val chatFeatures by derivedStateOf(structuralEqualityPolicy()) { features(this) }
    val renderers get() = chatFeatures.renderers
    val markdownPlugin get() = chatFeatures.markdown
    val compactBlocks get() = chatFeatures.compactBlocks
    private val blockInstruction by derivedStateOf {
        val level = chatFeatures.uiLevel
        markdownPlugin?.takeUnless { level == OpenUILevel.Off }?.instruction?.let { rules ->
            if (level.guidance == null) rules else "$rules\n\n${level.guidance}"
        }
    }
    val optionalUIInstruction get() = if (chatFeatures.uiLevel.question != null && ChatComponents.format in draftPlan.components) blockInstruction else null
    val tavernEnabled get() = chatFeatures.tavern
    val mvuEnabled get() = chatFeatures.mvu
    val separateMvu get() = mvuEnabled && chatFeatures.separateMvu && supportsMvuAnalysis()
    val variablesEnabled get() = tavernEnabled || mvuEnabled
    val tavernFrontend get() = if (tavernEnabled) chatFeatures.frontend else null
    // 正文增量只改变未完成的末行，不参与变量回放和历史筛选。
    val storyPath by derivedStateOf(structuralEqualityPolicy()) { transcriptPath.filterNot { it.interrupted } }
    val storyReplay by derivedStateOf(referentialEqualityPolicy()) {
        if (!variablesEnabled) return@derivedStateOf null
        val path = storyPath
        val branch = active
        val global = branch.tavernGlobals
        storyLoading.prepared?.takeIf { it.path === path && it.branch == branch.id && it.global == global }
            ?: TavernReplay(path, branch.id, global)
    }
    val story by derivedStateOf { storyReplay?.let { TavernStory(it, active.tavernFrames) } }

    private class StoryLoading {
        val lock = Mutex()
        var prepared by mutableStateOf<TavernReplay?>(null)
    }
    private var storyLoading by mutableStateOf(StoryLoading())

    val storyReady by derivedStateOf(structuralEqualityPolicy()) {
        if (!variablesEnabled) return@derivedStateOf true
        val prepared = storyLoading.prepared?.path
        // 首次进入分页会话等后台构建剧情。之后追加消息时，已有的热页可直接复用。
        prepared === storyPath || storyPath.none { it.page != null && (prepared == null || !it.page.loaded) }
    }

    // 列表和酒馆脚本共用当前路径的准备结果。分支或回看位置变化后重新取路径。
    suspend fun prepareStory(load: suspend (List<ChatMessage>) -> Unit) = withContext(Dispatchers.Default) {
        val loading = storyLoading
        loading.lock.withLock {
            while (variablesEnabled && loading === storyLoading) {
                val path = readChatSnapshot { storyPath }
                if (loading.prepared?.path !== path) load(path)
                val replay = readChatSnapshot {
                    if (loading === storyLoading && path === storyPath) storyReplay else null
                } ?: continue
                loading.prepared = replay
                return@withLock
            }
        }
    }

    fun publishReplay(replay: TavernReplay) {
        if (active.id == replay.branch && replay.path === storyPath && storyReady) storyLoading.prepared = replay
    }

    val storyVariables by derivedStateOf(structuralEqualityPolicy()) { storyReplay?.values.orEmpty() }
    val memory = ConversationMemory(this, client, store)
    val summary get() = memory.active(active, messages.size)
    val uncoveredIndices by derivedStateOf { messages.visibleIndices(summary?.covered ?: 0) }
    /** 选择器按新版卡片排序，已开始的旧版本仍可沿原分支继续。 */
    val openings: List<Int> get() = buildSet {
        role.openings.forEachIndexed { index, text -> add(if (text.isBlank()) -1 else role.openingIds[index]) }
        branches.forEach { add(it.opening) }
    }.toList()

    fun openingLabel(id: Int): String {
        if (id == -1) return "原剧情"
        val index = role.openingIds.indexOf(id)
        return if (index < 0) "旧版开场白" else "开场白 ${index + 1}"
    }
    private var lastVisit = paths.maxOf { it.visited }
    private var returnPosition: Pair<Branch, Int>? = null
    var nextMessageId = maxOf(nextId, paths.maxOf { it.messages.lastOrNull()?.id ?: 0 } + 1)
        private set

    // 0 表示跟随分支末尾。回看时只截取可见路径，原分支的后续仍保存在 active.messages。
    private var cursor by mutableStateOf(node)
    val inHistory get() = cursor != 0
    val historyPosition get() = cursor
    // 回看期间选的身份暂存到负节点，发送时只继承到新分支。
    val pendingPersona get() = when {
        !inHistory -> null
        cursor == HistoryStart -> PersonaUse(id, active.id, PendingHistoryStart)
        else -> PersonaUse(id, active.id, -cursor)
    }
    val transcriptPath by derivedStateOf(referentialEqualityPolicy()) {
        val path = active.rows
        when (cursor) {
            0 -> path
            HistoryStart -> emptyList()
            else -> path.take(path.indexOfFirst { it.id == cursor } + 1)
        }
    }
    val messages: List<ChatMessage> get() = if (inHistory) transcriptPath else active.messages

    var lastRequest by mutableStateOf(lastRequest)
        private set
    private var pendingPreview by mutableStateOf(pendingPreview)
    val historyLoaded get() = pendingPreview == null
    val sessionPreview get() = pendingPreview?.ifEmpty { null }
        ?: messages.lastOrNull()?.takeUnless { it.page?.loaded == false }?.text?.take(120)

    fun releasePages() {
        storyLoading = StoryLoading()
        branches.forEach { branch ->
            branch.messages.forEach { it.page?.release() }
        }
    }

    fun restoreHistory(paths: List<Branch>, request: RequestSnapshot?) {
        if (historyLoaded) return
        val selected = active.id
        branches.clear()
        branches.addAll(paths)
        active = paths.first { it.id == selected }
        nextMessageId = maxOf(nextMessageId, paths.maxOf { it.messages.lastOrNull()?.id ?: 0 } + 1)
        lastRequest = request
        pendingPreview = null
    }

    var assisting by mutableStateOf(false)
        private set
    val chatAgent get() = chatFeatures.agentOverride ?: library.settingsFor(preset).chatAgent
    val canStop get() = (generating && !savingMessage) || assisting
    var judgingUI by mutableStateOf(false)
        private set
    var checkingBudget by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
    var draft: String
        get() = active.draft
        set(value) {
            notice = null
            pendingPrediction = null
            active.draft = value
            if (value.isBlank()) active.draftData = null
            store?.draft(id, active.id, value, active.draftData)
        }

    fun removeDraftData() {
        active.draftData = null
        store?.draft(id, active.id, draft)
    }

    private fun blockMessage(branch: Branch, message: ChatMessage): ChatMessage? {
        if (active !== branch || markdownPlugin == null || message.fromUser || message.interrupted) return null
        return messages.firstOrNull { it.id == message.id && it.contentRevision == message.contentRevision }
    }

    fun chooseBlock(branch: Branch, message: ChatMessage, text: String, data: String?) {
        if (blockMessage(branch, message) != null) fillDraft(text, data)
    }

    fun fillDraft(text: String, data: String? = null) {
        if (busy || text.isBlank()) return
        if (draft.isNotEmpty()) {
            notice = "请先处理当前草稿"
            return
        }
        active.draftData = data
        draft = text
    }

    fun saveBlock(branch: Branch, message: ChatMessage, block: String, value: String) {
        val current = blockMessage(branch, message) ?: return
        val owner = blockPrefix(branch.id) + block
        if (current.extension(owner) == value) return
        val data = MessageExtension(current.contentRevision, value)
        replaceMessage(current.copy(extensions = current.extensions + (owner to data)))
        store?.blockState(id, current.id, owner, data)
    }

    var generatingBranch by mutableStateOf<Branch?>(null)
        private set
    val generating get() = generatingBranch != null
    // 原地重生成只在聊天列表预览，完整保存前，消息树和插件仍读取原回复。
    var replacementStream by mutableStateOf<Branch?>(null)
        private set
    var pendingReasoning by mutableStateOf("")
        private set
    var reasoningStart = TimeSource.Monotonic.markNow()
        private set
    private var replyJob: Job? = null
    private var endLiveReply: ((Boolean) -> Unit)? = null
    private var replyScope: CoroutineScope? = null
    private var budgetJob: Job? = null
    var savingMessage by mutableStateOf(false)
        private set
    val busy get() = generating || checkingBudget || savingMessage

    fun rename(value: String) {
        if (value.isBlank()) return
        titleJob?.cancel()
        storedTitle = value.trim()
        store?.rename(id, storedTitle)
    }

    fun cancelTasks() {
        branches.forEach {
            it.compression?.result?.cancel()
            it.organizing?.cancel()
            it.backgroundCheck?.cancel()
            it.analysis?.cancel()
            it.replyPrediction?.result?.cancel()
        }
        titleJob?.cancel()
        budgetJob?.cancel()
        replyScope = null
        stop()
    }

    private fun clearPendingPersona() {
        val use = pendingPersona ?: return
        if (library.personas.remove(use) != null) store?.clearPersona(use)
    }

    fun select(branch: Branch, node: Int = 0) {
        if (savingMessage) return
        val destination = when {
            node == HistoryStart && branch.messages.isEmpty() -> 0
            node == branch.messages.lastOrNull()?.id -> 0
            else -> node
        }
        if (branch == active && destination == cursor) return
        returnPosition = if (destination != 0) active to cursor else null
        moveTo(branch, destination)
    }

    fun returnToOrigin() {
        if (savingMessage) return
        val origin = returnPosition
        returnPosition = null
        moveTo(origin?.first ?: active, origin?.second ?: 0)
    }

    private fun moveTo(branch: Branch, node: Int) {
        notice = null
        pendingPrediction = null
        if (branch.opening == active.opening) clearPendingPersona()
        active = branch
        cursor = node
        branch.position = node
        branch.visited = ++lastVisit
        store?.select(id, branch.id, node, branch.visited)
    }

    private fun lastBranch(openingId: Int) = branches.filter { it.opening == openingId }.maxByOrNull { it.visited }

    fun openingText(openingId: Int): String {
        val existing = lastBranch(openingId)
        if (existing != null) return existing.messages.firstOrNull()?.text ?: "空白对话"
        val index = role.openingIds.indexOf(openingId)
        if (index < 0) return "空白对话"
        return role.greeting(index, library.name(library.personas[PersonaUse(id)]))
    }

    /** 仅首次进入时创建起点。已有开场保留消息原文，后续分叉按各自最后的访问位置恢复。 */
    fun selectOpening(openingId: Int) {
        if (savingMessage || active.opening == openingId || openingId !in openings) return
        // 切换开场不是回看历史，不能把另一段剧情记成「回到原处」的目标。
        returnPosition = null
        val existing = lastBranch(openingId)
        if (existing != null) {
            moveTo(existing, existing.position)
            return
        }
        val greeting = if (openingId < 0) null else ChatMessage(nextMessageId++, 0, false, openingText(openingId), sentAt = messageTime())
        val branch = Branch(branches.last().id + 1, listOfNotNull(greeting), visited = ++lastVisit, opening = openingId)
        branches.add(branch)
        active = branch
        cursor = 0
        notice = null
        store?.saveBranch(id, branch, greeting, select = true)
    }

    private fun replaceMessage(message: ChatMessage) {
        for (branch in branches) {
            val index = branch.messages.indexOfFirst { it.id == message.id }
            if (index >= 0) branch.replaceMessage(index, message)
        }
    }

    fun affectedMemories(message: ChatMessage) = branches.count { branch ->
        val index = branch.messages.indexOfFirst { it.id == message.id }
        index >= 0 && branch.summaries.affectedBy(index).isNotEmpty()
    }

    suspend fun editMessage(message: ChatMessage, text: String, updateMemory: Boolean = false): Boolean {
        if (busy || text.isBlank()) return false
        val current = messages.firstOrNull { it.id == message.id } ?: return false
        if (current.contentRevision != message.contentRevision) return false
        if (current.text == text) return true
        val revision = current.contentRevision + 1
        val edited = current.copy(text = text, contentRevision = revision,
            extensions = if (current.hiddenFromPrompt) hiddenExtension(revision) else emptyMap())
        val updated = if (variablesEnabled) edited.withVariableCommands() else edited
        return saveEdit(current, updated, updateMemory)
    }

    suspend fun editCardOpening(row: TavernRow): Boolean {
        val current = messages.firstOrNull() ?: return false
        if (busy || current !== row.original) return false
        val updated = row.editOpening()
        if (updated.text.isBlank()) return false
        return saveEdit(current, updated, updateMemory = false)
    }

    private fun Branch.cancelSummaryTasks(index: Int) {
        backgroundCheck?.cancel()
        organizing?.cancel()
        compression?.takeIf { it.covered > index }?.let {
            it.result.cancel()
            compression = null
        }
    }

    private fun Branch.invalidateSummaries(versions: List<Int>) {
        for (i in summaries.indices) {
            val record = summaries[i]
            if (record.version in versions) summaries[i] = record.copy(stale = true)
        }
    }

    private suspend fun saveEdit(current: ChatMessage, updated: ChatMessage, updateMemory: Boolean): Boolean {
        savingMessage = true
        try {
            val invalidate = mutableMapOf<Int, List<Int>>()
            for (branch in branches) {
                val index = branch.messages.indexOfFirst { it.id == current.id }
                if (index < 0) continue
                branch.cancelSummaryTasks(index)
                if (updateMemory) invalidate[branch.id] = branch.summaries.affectedBy(index)
            }
            if (store?.edit(id, updated, invalidate) == false) return false
            for (branch in branches) {
                val versions = invalidate[branch.id] ?: continue
                branch.invalidateSummaries(versions)
            }
            // 保存正文期间，其他插件仍可写入上一版本的扩展。
            val before = tree.node(current.id).message
            val saved = updated.copy(extensions = before.extensions + updated.extensions)
            replaceMessage(saved)
            events.edited(id, before, saved)
            return true
        } finally {
            savingMessage = false
        }
    }

    suspend fun saveExtension(messageId: Int, owner: String, data: MessageExtension, globals: String? = null): Boolean {
        if (tree.nodeOrNull(messageId)?.message?.contentRevision != data.basedOnRevision) return false
        if (generatingBranch?.messages?.lastOrNull()?.id == messageId) return false
        if (store?.saveExtension(id, messageId, owner, data, globals) == false) return false
        // 扩展写入不占用正文编辑锁。提交后从最新节点合并，保留并行完成的其他扩展。
        val current = tree.nodeOrNull(messageId)?.message ?: return false
        if (current.contentRevision != data.basedOnRevision) return false
        replaceMessage(current.copy(extensions = current.extensions + (owner to data)))
        return true
    }

    private class Fork(val branch: Branch, val pending: PersonaUse?, val rollback: () -> Unit)

    private fun fork(path: List<ChatMessage>, origin: Branch, position: Int, persona: String?): Fork {
        val next = Branch(branches.last().id + 1, path, visited = ++lastVisit, opening = origin.opening)
        val prefix = blockPrefix(origin.id)
        val copied = mutableListOf<ChatMessage>()
        for ((index, message) in path.withIndex()) {
            val inherited = buildMap {
                for ((owner, data) in message.extensions) {
                    if (owner == tavernPageOwner(origin.id)) put(tavernPageOwner(next.id), data)
                    if (owner.startsWith(prefix) && data.basedOnRevision == message.contentRevision) {
                        put(blockPrefix(next.id) + owner.removePrefix(prefix), data)
                    }
                }
            }
            if (inherited.isEmpty()) continue
            val copy = message.copy(extensions = message.extensions + inherited)
            copied.add(message)
            replaceMessage(copy)
            next.messages[index] = copy
        }
        next.memoryVersion = origin.memoryVersion
        next.summaries.addAll(origin.summaries.filter { it.at <= path.size })
        // 新分支继承分支起点及分叉前的身份切换，后续剧情中的身份不带过来。
        val nodes = path.mapTo(mutableSetOf(0)) { it.id }
        val inherited = library.personas.filterKeys { it.chat == id && it.branch == origin.id && it.node in nodes }
        for ((use, persona) in inherited) library.personas[use.copy(branch = next.id)] = persona
        val personaNode = if (position == HistoryStart) 0 else position
        if (position != 0 && personaNode in nodes && persona != null) {
            library.personas[PersonaUse(id, next.id, personaNode)] = persona
        }
        val selected = active == origin && cursor == position
        val previous = returnPosition
        val pending = pendingPersona?.takeIf { selected && it in library.personas }
        val pendingId = pending?.let { library.personas.remove(it) }
        if (selected) {
            returnPosition = null
            active = next
            cursor = 0
        }
        branches.add(next)
        return Fork(next, pending) {
            if (active === next) {
                moveTo(origin, position)
                returnPosition = previous
                if (pending != null && pendingId != null) library.personas[pending] = pendingId
            }
            branches.remove(next)
            library.personas.keys.removeAll { it.chat == id && it.branch == next.id }
            copied.forEach(::replaceMessage)
        }
    }

    fun stop() {
        if (assisting) {
            budgetJob?.cancel()
            return
        }
        val branch = generatingBranch ?: return
        if (savingMessage) return
        replyJob?.cancel()
        if (replacementStream != null) clearReply() else finishReply(branch, stopped = true)
        if (tavernEnabled || branch.generationStart != null) branch.tavernEvent("generation_stopped")
    }

    private fun completedReply(last: ChatMessage, owner: String?, payload: String?, stopped: Boolean): ChatMessage {
        val reply = if (owner != null && payload != null) {
            last.copy(interrupted = false, text = last.text.trimEnd(),
                extensions = last.extensions + (owner to MessageExtension(last.contentRevision, payload)))
        } else last.copy(interrupted = false)
        val completed = when {
            stopped && reply.text.contains("<UpdateVariable", true) -> reply.copy(
                extensions = reply.extensions + (TavernStopped to MessageExtension(reply.contentRevision, "1")))
            variablesEnabled && !stopped -> reply.withVariableCommands()
            else -> reply
        }
        return if (stopped) completed.copy(extensions = completed.extensions +
            (StoppedReply to MessageExtension(completed.contentRevision, "1"))) else completed
    }

    // 自然结束和主动停止都保留普通回复。首段前停止时没有回复节点需要更新。
    private fun finishReply(branch: Branch, owner: String? = null, payload: String? = null, stopped: Boolean = false) {
        pendingReasoning = ""
        if (branch.awaitingFirstChunk) {
            branch.awaitingFirstChunk = false
            // 发送事务可能仍在队列中，停止时不能把未保存的消息写成分支末端。
            store?.stopWaiting(id, branch.id, branch.messages.lastOrNull()?.id ?: 0)
        } else {
            val result = completedReply(branch.messages.last(), owner, payload, stopped)
            branch.messages[branch.messages.lastIndex] = result
            branch.endReply()
            store?.updateReply(id, result)
            replyScope?.let { checkAfterReply(it, branch) }
        }
        clearReply(completed = !stopped)
    }

    private fun clearReply(completed: Boolean = false) {
        closeLiveReply(completed)
        pendingReasoning = ""
        replacementStream = null
        generatingBranch = null
        replyJob = null
        replyScope = null
    }

    private fun closeLiveReply(completed: Boolean = false) {
        endLiveReply?.invoke(completed)
        endLiveReply = null
    }

    private var pendingPrediction: ChatMessage? = null

    suspend fun predict(prefix: String, scope: CoroutineScope, allowRequest: Boolean): String {
        val model = library.fastModel(id, library.predictionModel) ?: return ""
        val service = library.services[model.serviceId] ?: return ""
        val presetId = preset.id
        val settings = library.settingsFor(preset)
        val instructions = (if (prefix.isEmpty()) settings.replyBlocks else settings.suffixBlocks).predictionInstructions()
        if (instructions.isEmpty()) return ""
        val branch = active
        val source = messageContext(messages.toList(), branch, prefix)
        val indices = source.visible.takeLast(6)
        val history = withContext(Dispatchers.Default) {
            indices.map { source.modelPath[it] }.filter { it.text.isNotBlank() }
        }
        if (branch !== active || source.path != messages) return ""
        val parts = predictionParts(instructions, history, role.title, source.input.promptTurn)
        if (prefix.isNotEmpty()) return client.predictInput(service, model, parts, source.input.promptTurn)

        // 空框候选随分支保留，切走后仍可完成请求。编辑历史或更换模型后重新预测。
        val context = history.map { it.id to it.text }
        val afterReply = pendingPrediction != null && pendingPrediction == indices.lastOrNull()?.let { messages[it] }
        pendingPrediction = null
        branch.replyPrediction?.let {
            if (it.service === service && it.model == model && it.context == context &&
                it.presetId == presetId && it.instructions == instructions) {
                return it.result.await()
            }
        }
        if (!afterReply && !allowRequest) return ""
        branch.replyPrediction?.result?.cancel()
        val result = scope.async(start = CoroutineStart.LAZY) {
            val text = client.predictInput(service, model, parts, "")
            if (text.isBlank() && branch.replyPrediction?.result === coroutineContext.job) branch.replyPrediction = null
            text
        }
        branch.replyPrediction = ReplyPrediction(service, model, presetId, instructions, context, result)
        return result.await()
    }

    // 编辑共同历史时只复用未变化的前缀。修改的后缀作为新分支一次落盘。
    suspend fun saveCardRows(
        start: Int, rows: List<TavernRow>, patch: (List<ChatMessage>, String) -> MessageExtension?
    ): Boolean {
        if (busy) return false
        val origin = active
        val position = cursor
        val path = messages.take(start)
        val sender = library.persona(this, messages)
        val split = position != 0 || start < messages.size
        val target = if (split) branches.last().id + 1 else origin.id
        val keys = mutableMapOf<String, String>()
        var parent = path.lastOrNull()?.id ?: 0
        val added = rows.mapTo(mutableListOf()) { row ->
            row.message(nextMessageId++, parent, sender, origin.id, target, keys).also { parent = it.id }
        }
        if (added.isNotEmpty()) {
            val owner = tavernPageOwner(target)
            patch(path + added, owner)?.let { extra ->
                val tip = added.last()
                added[added.lastIndex] = tip.copy(tip.extensions + (owner to extra))
            }
        }
        val changes = if (split) rows.cardEvents(start, messages.size) else null
        val fork = if (split) fork(path, origin, position, sender) else null
        val branch = fork?.branch ?: origin
        if (split) {
            branch.cardChanges = changes
            for ((i, row) in rows.withIndex()) {
                val old = row.original ?: continue
                val persona = library.personas[PersonaUse(id, origin.id, old.id)] ?: continue
                library.personas[PersonaUse(id, branch.id, added[i].id)] = persona
            }
        }
        val inherited = if (!split) emptyMap() else library.personas.filterKeys { it.chat == id && it.branch == branch.id }
        savingMessage = true
        try {
            branch.messages.addAll(added)
            branch.awaitingFirstChunk = false
            branch.error = null
            if (store?.saveBranch(id, branch, null, select = split, inherited = inherited, clearPersona = fork?.pending,
                    copyHistory = split, additions = added)?.await() == false) {
                if (fork != null) fork.rollback() else branch.messages.removeAll(added.toSet())
                notice = "保存失败，请重试"
                return false
            }
            status = ChatStatus.Saved
            return branch === active
        } finally {
            savingMessage = false
        }
    }

    fun triggerFromCard(scope: CoroutineScope) {
        val branch = active
        val path = messages.toList()
        val position = cursor
        prepareRequest(scope, path, continuing = path.lastOrNull()?.fromUser != true) { request ->
            if (active !== branch || position != cursor || path != messages) return@prepareRequest
            val fork = if (position == 0) null else fork(path, branch, position, library.persona(this, path))
            generate(scope, branch, path.lastOrNull(), request, fork)
        }
    }

    fun send(scope: CoroutineScope, onSent: (Int) -> Unit = {}) {
        val pending = active.analysis
        if (pending != null && !busy) {
            val branch = active
            val position = cursor
            val input = draft
            checkingBudget = true
            budgetJob = scope.launch {
                try { pending.join() } finally { checkingBudget = false }
                if (branch === active && cursor == position && draft == input) send(scope, onSent)
            }
            return
        }
        val prompt = draft.trim()
        val origin = active
        val position = cursor
        val path = messages.toList()
        val sender = library.persona(this, path)
        prepareRequest(scope, path, prompt, continuing = prompt.isEmpty()) { request ->
            if (prompt.isEmpty() && origin.draft.isNotBlank()) return@prepareRequest
            val originalDraft = origin.draft
            val data = origin.draftData
            origin.draft = ""
            origin.draftData = null
            val fork = if (position == 0) null else fork(path, origin, position, sender)
            if (prompt.isEmpty()) {
                generate(scope, origin, path.lastOrNull(), request, fork)
                return@prepareRequest
            }
            val parentId = path.lastOrNull()?.id ?: 0
            val userMessage = ChatMessage(nextMessageId++, parentId, fromUser = true, text = prompt,
                extensions = if (data == null) emptyMap() else mapOf(TurnData to MessageExtension(0, data)),
                senderId = sender, sentAt = messageTime())
            (fork?.branch ?: origin).messages.add(userMessage)
            onSent(userMessage.id)
            generate(scope, origin, userMessage, request, fork, originalDraft)
        }
    }

    fun retry(scope: CoroutineScope) {
        if (generating || inHistory || !active.awaitingFirstChunk) return
        // 重试复用原用户消息，输入框里可能已经是下一轮的草稿。
        val origin = active
        val path = messages.toList()
        prepareRequest(scope, path, continuing = path.lastOrNull()?.fromUser != true) {
            generate(scope, origin, path.lastOrNull(), it)
        }
    }

    fun canReplaceReply(message: ChatMessage): Boolean {
        if (inHistory || message.fromUser || message.parentId == 0 || active.awaitingFirstChunk) return false
        val last = active.messages.lastOrNull() ?: return false
        return last.id == message.id && last.contentRevision == message.contentRevision &&
            tree.node(message.id).references == 1
    }

    private fun Branch.clearReplyTasks() {
        analysis?.cancel()
        analysis = null
        analysisPreview = null
        analysisError = null
        replyPrediction?.result?.cancel()
        replyPrediction = null
        pendingPrediction = null
    }

    suspend fun deleteMessage(
        message: ChatMessage, following: Boolean, commit: suspend (MessageDeletion) -> Boolean
    ): Boolean {
        if (busy) return false
        val branch = active
        val index = messages.indexOfFirst { it.id == message.id && it.contentRevision == message.contentRevision }
        if (index < 0) return false
        savingMessage = true
        try {
            val suffix = branch.messages.toList().subList(index, branch.messages.size)
            val copies = if (following || suffix.size == 1) emptyMap() else {
                val firstId = nextMessageId
                withContext(Dispatchers.Default) {
                    copyAfterDeletion(suffix, branch.id, firstId)
                }
            }
            val deletion = MessageDeletion(this, index, suffix, copies)
            branch.cancelSummaryTasks(index)
            if (!withContext(NonCancellable) { commit(deletion) }) {
                notice = "删除失败，请重试"
                return false
            }
            branch.clearReplyTasks()
            branch.summaries.removeAll { it.at > index }
            branch.summaries.addAll(deletion.summaries)
            for ((use, persona) in deletion.personas) {
                if (persona == null) library.personas.remove(use) else library.personas[use] = persona
            }
            nextMessageId = deletion.nextId
            branch.messages.removeRange(index, branch.messages.size)
            branch.messages.addAll(copies.values)
            branch.opening = deletion.opening
            branch.position = deletion.position
            cursor = deletion.position
            returnPosition = if (cursor == 0) null else returnPosition?.let { (origin, node) ->
                origin to if (origin === branch) deletion.remap(node) else node
            }
            if (deletion.clearRequest) lastRequest = null
            branch.awaitingFirstChunk = false
            branch.error = null
            notice = null
            return true
        } finally {
            savingMessage = false
        }
    }

    fun regenerate(scope: CoroutineScope, message: ChatMessage, replace: Boolean = false) {
        if (busy || (replace && !canReplaceReply(message))) return
        val index = messages.indexOf(message)
        if (index < 0) return
        // 回复从父节点分叉；用户消息保留自身，分支末尾无回复时直接补生成。
        val path = messages.take(if (message.fromUser) index + 1 else index)
        val origin = active
        val position = cursor
        val sender = library.persona(this, path)
        prepareRequest(scope, path, continuing = path.lastOrNull()?.fromUser == false) {
            if (replace) {
                if (active !== origin || !canReplaceReply(message)) return@prepareRequest
                generate(scope, origin, path.lastOrNull(), it, regeneration = true, replacing = message)
            } else if (message.fromUser && origin.messages.lastOrNull()?.id == message.id) {
                generate(scope, origin, message, it, regeneration = true)
            } else {
                generate(scope, origin, path.lastOrNull(), it, fork(path, origin, position, sender), regeneration = true)
            }
        }
    }

    fun rewindToEdit(message: ChatMessage): Boolean {
        if (!message.fromUser) return false
        val index = messages.indexOf(message)
        if (index < 0) return false
        val data = message.extension(TurnData)
        if (data != null && active.draftData != null && data != active.draftData) {
            notice = "请先处理当前草稿的附加数据"
            return false
        }
        val target = if (index == 0) HistoryStart else messages[index - 1].id
        select(active, target)
        if (data != null) active.draftData = data
        draft = when {
            draft.isEmpty() -> message.text
            draft.endsWith('\n') -> draft + message.text
            else -> "$draft\n${message.text}"
        }
        return true
    }

    val scriptOverrides = mutableStateMapOf<String, Boolean>()
    class ScriptGroup(val owner: ScriptOwner, val rules: List<RegexScript>) {
        val title get() = owner.source.label
        fun key(script: RegexScript) = "${owner.source}:${owner.id}:${script.id}"
    }
    val scriptGroups by derivedStateOf {
        listOf(
            ScriptGroup(ScriptOwner.Global, library.globalScripts),
            ScriptGroup(ScriptOwner(ScriptSource.Preset, preset.id), library.settingsFor(preset).scripts),
            ScriptGroup(ScriptOwner(ScriptSource.Character, role.id), role.scripts)
        )
    }
    val scripts by derivedStateOf {
        scriptGroups.flatMap { group ->
            group.rules.filter { (scriptOverrides[group.key(it)] ?: it.enabled) && it.error == null }
                .map { if (it.enabled) it else it.copy(enabled = true) }
        }
    }

    private val ChatMessage.displayTarget get() = if (fromUser) Target.User else Target.Reply
    private val displayUser by derivedStateOf(structuralEqualityPolicy()) {
        library.name(library.persona(this, transcriptPath))
    }

    // 先准备末条缓存需要的规则签名，正文仍在显示时按最新状态校验。
    fun prepareDisplay() {
        if (scripts.isEmpty()) return
        val last = messages.lastOrNull() ?: return
        if (last.cachedDisplay != null) {
            scripts.forEach { if (it.applies(last.displayTarget, 0, display = true)) it.displayKey }
        }
    }

    fun displayText(message: ChatMessage, depth: Int, render: (DisplayInput) -> String = DisplayInput::render): String {
        val input = displayInput(message, depth)
        return if (input.rules.isEmpty()) input.text else render(input)
    }

    fun displayInput(message: ChatMessage, depth: Int): DisplayInput {
        val text = if (variablesEnabled && message.needsStoryForDisplay()) storyReplay?.text(message) else null
        return displayInput(text ?: message.text, message.displayTarget, depth, message.senderId)
    }

    fun reasoningInput(text: String, depth: Int) = displayInput(text, Target.Thought, depth, null)

    private fun displayInput(text: String, target: Target, depth: Int, sender: String?): DisplayInput {
        val rules = if (text.isEmpty()) emptyList() else scripts.filter { it.applies(target, depth, display = true) }
        if (rules.isEmpty()) return DisplayInput(text, rules, target, "", null)
        return DisplayInput(text, rules, target, role.title, if (sender == null) displayUser else library.name(sender))
    }

    var localPrompt by mutableStateOf<LocalPrompt?>(null)

    fun promptPlan(
        path: List<ChatMessage> = messages, input: String = draft.trim(), branch: Branch = active,
        personaId: String? = library.persona(this, path, branch),
        includeUI: Boolean = chatFeatures.uiLevel == OpenUILevel.Always, aiHits: Set<String> = emptySet(),
        turnData: String? = null, assistance: ChatAssistance? = null, recallTrace: RecallTrace? = null,
        history: SummaryHistory = memory.history(branch, path, input)
    ): PromptPlan {
        val settings = library.settingsFor(preset)
        val persona = personaId?.let { library.profiles[it] }
        val uses = library.bookUses(this, persona?.id).filterNot { it.disabled }
        val visible = path.filterNot { it.hiddenFromPrompt }
        val recent = if (history.covered == 0) visible else path.subList(history.covered, path.size).filterNot { it.hiddenFromPrompt }
        recallTrace?.uncovered = recent.size
        val snapshot = history.context.input.story
        val books = uses.mapNotNull { library.worldBooks[it.id]?.withTavernEntries(snapshot?.books?.get(it.id)) }
        val selected = experience(this) ?: localPrompt
        val local = (if (includeUI) blockInstruction else null)?.let { instruction ->
            (selected ?: LocalPrompt("OpenUI")).copy(format = listOfNotNull(
                selected?.format?.takeIf { it.isNotBlank() }, instruction
            ).joinToString("\n"))
        } ?: selected
        val plan = PromptPlan(role, persona, recent, input, books, settings, local,
            library.profiles.toMap(), bookSources = uses.associate { it.id to it.label }, scanDepth = library.scanDepth,
            summary = history.prefix(), scripts = scripts, story = snapshot, compactBlocks = compactBlocks,
            turnData = turnData,
            scan = ScanOptions(visible, id, library.recursionSteps, library.bookBudget,
                memory.chatModel, chatFeatures.scanAfterRegex, plotOnly = separateMvu, aiHits = aiHits,
                agentQueries = if (library.allowAgentBooks) assistance?.books.orEmpty() else emptySet(),
                agentBudget = assistance?.bookLimit, hidden = visible.size != path.size))
        val output = replyExtensions?.plan(this, branch, path, plan.input.promptTurn, preset.id, assistance = assistance,
            includeUI = includeUI && blockInstruction != null, history = history, trace = recallTrace)
            ?: return plan
        if (output.listeners.isEmpty() && output.recall.isEmpty() && output.fields.isEmpty()) return plan
        val prompt = (local ?: LocalPrompt("插件")).copy(output = output)
        return PromptPlan(plan.input.copy(local = prompt), plan.components)
    }

    // 普通预览与发送共用当前草稿的最终消息。调试明细仅由预览页持有。
    val draftPlan by derivedStateOf {
        Tokenizers.revision
        promptPlan(turnData = active.draftData)
    }
    val preview by derivedStateOf { draftPlan.compose() }

    // 停止输入后再订阅计划，预设、记忆或变量变化仍会刷新同一份草稿的预算。
    fun draftBudget(text: String, model: ChatModel, summaryModel: ChatModel) = snapshotFlow {
        if (draft != text || busy || !storyReady) null else draftPlan to uncoveredIndices.size
    }.onStart { delay(300) }.map { input ->
        input?.let { (plan, remaining) ->
            plan.input.checkBudget(plan.compose().parts, model, summaryModel, remaining)
        }
    }.flowOn(Dispatchers.Default)

    fun buildPrompt(path: List<ChatMessage> = messages, input: String? = null): List<PromptPart> =
        if (path == messages && input == null) preview.parts else promptPlan(path, input ?: draft.trim()).compose().parts

    private class Request(
        val service: ChatService, val config: ChatModel, val parts: List<PromptPart>, val preset: String,
        val structured: LocalPrompt?, val activations: List<String>, val output: ReplyOutput?,
        val uiDecision: OpenUIDecision?, val agentDetail: String?
    )

    private fun List<ChatMessage>.stageCount(positions: List<Int>, count: Int): Int {
        if (count == 0) return 0
        val end = positions[count - 1]
        val reply = positions.getOrNull(count)
        return if (this[end].fromUser && reply != null && !this[reply].fromUser && positions.size - count >= 3)
            count + 1 else count
    }

    private fun List<ChatMessage>.stageEnd(positions: List<Int>, count: Int) =
        positions[stageCount(positions, count) - 1] + 1

    data class CompressionRange(val target: Int, val compress: Int, val keep: Int)

    /** 只计算一次可容纳的原文上限。较短的保留选项仍按实际问答边界预览。 */
    suspend fun compressionRanges(plan: PromptPlan = promptPlan(messages, "")): List<CompressionRange> {
        val summaryModel = memory.model ?: return emptyList()
        val path = messages.toList()
        val positions = uncoveredIndices
        val available = positions.size - if (plan.input.sent == null) 0 else 1
        if (available <= 0) return emptyList()
        val settings = plan.input.settings
        if (!settings.history) return emptyList()
        val targets = listOf(settings.retentionTarget(), 10, 0)
        val model = memory.chatModel ?: summaryModel
        val budget = withContext(Dispatchers.Default) {
            plan.input.checkBudget(plan.compose().parts, model, summaryModel, positions.size, targets.max())
        }
        if (budget.turnTooLarge) return emptyList()
        return targets.map { target ->
            val count = path.stageCount(positions, maxOf(available - target, budget.compress))
            CompressionRange(target, count, available - count)
        }.distinctBy { it.compress }
    }

    private fun checkAfterReply(scope: CoroutineScope, branch: Branch) {
        if (branch.compression == null) checkHistory(scope, branch, branch.messages.toList())
    }

    fun compress(scope: CoroutineScope, keep: Int) {
        if (busy || active.compression?.result?.isActive == true) return
        checkHistory(scope, active, messages.toList(), keep)
    }

    /** 后台检查取完整分支，手动压缩只取当前可见路径。两者都不读取未提交的草稿。 */
    private fun checkHistory(scope: CoroutineScope, branch: Branch, path: List<ChatMessage>, keep: Int? = null) {
        val summaryModel = memory.model ?: return
        val model = memory.chatModel ?: summaryModel
        val records = branch.summaries.toList()
        branch.backgroundCheck?.cancel()
        branch.backgroundCheck = scope.launch {
            trackModelTask(coroutineContext.job)
            if (variablesEnabled) syncTavern(this@Conversation, branch)
            val context = messageContext(path, branch)
            val sources = if (context.filtersMessages) replyExtensions?.memorySources(this@Conversation, context).orEmpty() else emptyList()
            val history = withContext(Dispatchers.Default) {
                // 只预处理记忆实际引用的正文。回到主线程后仍按当前记录校验来源。
                for (source in sources) {
                    if (source.manual || source.range.last >= path.size) continue
                    for (index in source.range) {
                        ensureActive()
                        context.prompt(index)
                    }
                }
                SummaryHistory(branch, context, records)
            }
            val base = history.selected.lastOrNull()
            val plan = promptPlan(path, "", branch, history = history)
            val positions = path.visibleIndices(history.covered)
            val budget = withContext(Dispatchers.Default) {
                plan.input.checkBudget(plan.compose().parts, model, summaryModel, positions.size, keep)
            }
            if (budget.compress == 0 || memory.active(branch, path.size) != base || !summaryModel.matchesExceptThinking(memory.model) ||
                !model.matchesExceptThinking(memory.chatModel ?: summaryModel)) return@launch
            if (keep == null && (path != branch.messages || branch.compression != null)) return@launch
            val end = path.stageEnd(positions, budget.compress)
            memory.compress(scope, branch, path.size, end, base, summaryModel)
        }
    }

    private fun prepareRequest(
        scope: CoroutineScope,
        path: List<ChatMessage>,
        input: String = "",
        continuing: Boolean,
        start: (Request?) -> Unit
    ) {
        if (busy) return
        notice = null
        // 本地模拟回复没有远端模型配置，直接走同一套消息写入流程。
        val model = library.textModel(library.models[id]) ?: return start(null)
        val service = library.services.getValue(model.serviceId)
        if (service.needsKey) {
            notice = "请在模型设置中重新填写 API 密钥"
            return
        }
        val branch = active
        val sender = library.persona(this, path)
        val base = memory.active(branch, path.size, input)
        val covered = base?.covered ?: 0
        val summaryModel = memory.model ?: model
        val selected = experience(this)
        val features = chatFeatures
        val presetId = preset.id
        val data = branch.draftData.takeIf { input.isNotEmpty() }
        checkingBudget = true
        budgetJob = scope.launch {
            trackModelTask(coroutineContext.job)
            try {
                if (variablesEnabled) syncTavern(this@Conversation, branch)
                fun canUsePreview() = branch == active && path == messages && input == draft.trim()
                val usePreview = canUsePreview()
                val initial = if (usePreview) draftPlan else promptPlan(path, input, branch, sender, turnData = data)
                val checkTurn = !continuing && initial.input.turn.isNotBlank()
                if (checkTurn && initial.input.promptTurn.isBlank()) {
                    notice = "未发送，本轮输入经过滤后为空"
                    return@launch
                }
                val useAgent = chatAgent
                fun changed() = chatAgent != useAgent || experience(this@Conversation) !== selected || chatFeatures != features || preset.id != presetId ||
                    scripts != initial.input.scripts || separateMvu != initial.input.scan.plotOnly ||
                    !model.matchesExceptThinking(memory.chatModel) || library.services[model.serviceId] !== service ||
                    (input.isNotEmpty() && (input != branch.draft.trim() || data != branch.draftData))
                if (changed()) return@launch

                // 判断只发生在实际发送时。预算检查和压缩后的重组沿用本轮结果。
                val question = features.uiLevel.question
                var decision = when {
                    features.uiLevel == OpenUILevel.Off || ChatComponents.format !in initial.components -> null
                    question == null -> OpenUIDecision(true, "每轮生成")
                    else -> {
                        judgingUI = true
                        val result = try {
                            client.decideOpenUI(initial.input, library, question, features.uiModel, requestLog() != null) {
                                !changed()
                            }
                        } finally {
                            judgingUI = false
                        }
                        if (changed()) return@launch
                        result
                    }
                }
                val answers = mutableMapOf<String, Boolean>()
                fun withAssistance(value: ChatAssistance) =
                    promptPlan(path, input, branch, sender, turnData = data, assistance = value)
                var assistance = if (useAgent) {
                    assisting = true
                    try {
                        assist(client, initial.input, branch, path, answers, ::withAssistance) { !changed() }
                    } finally {
                        assisting = false
                    }
                } else null
                if (changed()) return@launch
                val assisted = assistance?.let(::withAssistance) ?: initial
                val hits = client.decideBooks(assisted, library, answers)
                if (changed()) return@launch
                val reusePreview = assistance == null && hits.isEmpty()
                fun rebuild() = promptPlan(path, input, branch, sender, decision?.include == true, hits, data, assistance)
                val candidate = if (question != null && decision?.include == true) rebuild() else null
                val expanded = candidate?.compose()
                // 若去掉全部历史也放不下卡片说明，直接使用原组合，避免无效压缩。
                if (expanded != null && withContext(Dispatchers.Default) {
                    val fixed = expanded.parts.filterNot {
                        it.purpose == PromptPurpose.History || it.purpose == PromptPurpose.Summary
                    }
                    countInput(model, fixed).total > model.inputLimit
                }) {
                    decision = decision?.copy(include = false, reason = "需要界面，输入预算不足")
                }
                val inject = question != null && decision?.include == true
                var plan = candidate?.takeIf { inject } ?: if (hits == assisted.input.scan.aiHits) assisted else rebuild()
                var composed = expanded?.takeIf { inject } ?: if (usePreview && reusePreview) preview else plan.compose()
                val positions = path.visibleIndices(covered)
                // 继续指令只发给模型，不创建用户节点。检查预算时也为它留出空间。
                fun outgoing(parts: List<PromptPart>) = if (!continuing) parts else parts.toMutableList().apply {
                    val position = if (lastOrNull()?.purpose == PromptPurpose.Format) lastIndex else size
                    add(position, PromptPart("user", "请继续当前对话，发出下一条回复，不要代替用户发言。"))
                }
                suspend fun measure() = withContext(Dispatchers.Default) {
                    plan.input.checkBudget(outgoing(composed.parts), model, summaryModel, positions.size)
                }
                var budget = measure()
                suspend fun recompose(value: ChatAssistance?) {
                    assistance = value
                    plan = rebuild()
                    composed = plan.compose()
                    budget = measure()
                }
                suspend fun trimAssistance() {
                    val extra = assistance ?: return
                    if (budget.excess <= 0 || budget.turnTooLarge) return
                    // 先保留普通命中和记忆，剩余空间按完整条目分给补查，超限才退回普通聊天。
                    val detail = "${extra.detail} · 已精简补查"
                    if (extra.books.isNotEmpty()) {
                        recompose(extra.copy(books = emptySet(), detail = detail))
                        if (budget.excess < 0) recompose(extra.copy(bookLimit = -budget.excess, detail = detail))
                    }
                    if (budget.excess > 0) recompose(ChatAssistance(detail = detail))
                }
                trimAssistance()
                if (changed()) return@launch
                if (budget.turnTooLarge) {
                    if (active == branch) notice = "未发送，本轮输入已超出可用预算"
                    return@launch
                }
                // 后台压缩和发送复用同一任务。等待期间可以查看其他分支，发送仍使用提交时的路径。
                branch.backgroundCheck?.join()
                if (changed()) return@launch
                val ongoing = branch.compression
                // 回到更早的节点时，后面的摘要不适用。仅在旧节点也需要压缩时排队。
                if (budget.compress > 0 && ongoing != null && ongoing.at > path.size) {
                    ongoing.result.join()
                    if (changed()) return@launch
                }
                val pending = branch.compression?.takeIf { plan.input.settings.history && it.at <= path.size }
                val updated = memory.active(branch, path.size, input) != base
                val request = when {
                    pending != null && (pending.error == null || budget.compress > 0) -> pending.result
                    !updated && budget.compress > 0 ->
                        memory.compress(scope, branch, path.size, path.stageEnd(positions, budget.compress), base, summaryModel, turn = input)
                    else -> null
                }
                if (request != null && !request.await()) return@launch
                if (changed()) return@launch
                if (request != null || updated) {
                    recompose(assistance)
                    trimAssistance()
                } else {
                    val latest = if (!inject && reusePreview && canUsePreview()) preview.parts
                        else rebuild().compose().parts
                    if (latest != composed.parts) return@launch
                }
                val messagesToSend = outgoing(composed.parts)
                val finalParts = if (!tavernEnabled) messagesToSend else try {
                    prepareTavern(this@Conversation, branch, messagesToSend)
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    notice = "角色卡脚本未能完成请求处理"
                    return@launch
                }
                if (checkTurn && finalParts.none { it.purpose == PromptPurpose.Turn && it.text.isNotBlank() }) {
                    notice = "未发送，角色卡脚本移除了本轮输入"
                    return@launch
                }
                val tokens = if (finalParts === messagesToSend) budget.tokens else withContext(Dispatchers.Default) {
                    countInput(model, finalParts)
                }
                if (changed()) return@launch
                if (tokens.total > model.inputLimit) {
                    if (active == branch) notice = "未发送，预计超出 ${library.tokenUnit.format(tokens.total - model.inputLimit)}"
                } else {
                    val structured = selected?.takeIf {
                        it.extensionOwner != null && ChatComponents.format in plan.components
                    }
                    start(Request(service, model, finalParts, preset.id, structured, composed.activations,
                        plan.input.local?.output, decision, assistance?.detail))
                }
            } finally {
                checkingBudget = false
            }
        }
    }

    private fun restoreUnsent(origin: Branch, branch: Branch, input: ChatMessage, originalDraft: String) {
        val start = branch.messages.indexOfFirst { it.id == input.id }
        if (start < 0) return
        // 停止后立即续发的输入也依赖这条消息，按发送顺序一起退回草稿。
        val unsent = branch.messages.subList(start, branch.messages.size)
        val drafts = buildList {
            add(originalDraft)
            for (i in 1 until unsent.size) add(unsent[i].text)
            if (origin.draft.isNotEmpty()) add(origin.draft)
            if (branch !== origin && branch.draft.isNotEmpty()) add(branch.draft)
        }
        unsent.clear()
        origin.draftData = input.extension(TurnData)
        origin.draft = drafts.joinToString("\n")
        store?.draft(id, origin.id, origin.draft, origin.draftData)
    }

    private fun generate(
        scope: CoroutineScope,
        origin: Branch,
        userMessage: ChatMessage?,
        request: Request?,
        fork: Fork? = null,
        originalDraft: String? = null,
        regeneration: Boolean = false,
        replacing: ChatMessage? = null
    ) {
        val branch = fork?.branch ?: origin
        val waiting = branch.awaitingFirstChunk
        val error = branch.error
        val parentId = userMessage?.id ?: 0
        val variables = tavernEnabled
        replyScope = scope
        generatingBranch = branch
        val stream = if (replacing == null) branch else Branch(branch.id, emptyList()).also { replacementStream = it }
        stream.awaitingFirstChunk = true
        stream.error = null
        val inherited = if (fork != null) {
            library.personas.filterKeys { it.chat == id && it.branch == branch.id }
        } else emptyMap()
        val firstSend = status == ChatStatus.Draft && userMessage?.fromUser == true
        val saved = if (replacing != null) null else store?.saveBranch(id, branch, userMessage, select = fork != null && active == branch,
            clearDraftOf = origin.id.takeIf { fork != null && originalDraft != null },
            clearPersona = fork?.pending, inherited = inherited, copyHistory = fork != null)

        replyJob = scope.launch(start = if (saved != null || firstSend) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            if (request != null) trackModelTask(coroutineContext.job)
            // 用户消息和回复分开落盘，只有父节点提交成功后才能开始生成。
            if (saved != null && !withContext(NonCancellable) { saved.await() }) {
                if (originalDraft != null && userMessage != null) restoreUnsent(origin, branch, userMessage, originalDraft)
                branch.awaitingFirstChunk = waiting
                branch.error = error
                fork?.rollback()
                if (isActive || replyJob === coroutineContext.job) clearReply()
                notice = "保存失败，请重试"
                return@launch
            }
            if (firstSend) status = ChatStatus.Saved
            if (!isActive) {
                if (replyJob === coroutineContext.job) clearReply()
                return@launch
            }
            val activations = request?.activations ?: promptPlan(
                if (replacing == null) branch.messages else branch.messages.dropLast(1), "", branch
            ).compose().activations
            if (variables) {
                val type = JsonPrimitive(if (regeneration) "regenerate" else "normal")
                val options = JsonObject(emptyMap())
                branch.tavernEvent("generation_started", type, options, JsonPrimitive(false))
                branch.tavernEvent("GENERATION_AFTER_COMMANDS", type, options, JsonPrimitive(false))
            }
            var replyId = -branch.id
            val onText = { chunk: String ->
                appendReply(stream, parentId, chunk, activations, replacing)
                if (replacing == null) replyId = stream.messages.last().id
                if (variables) branch.tavernEvent("stream_token_received", JsonPrimitive(stream.messages.last().text))
            }
            val structured = request?.structured
            val decoder = if (structured != null) StructuredReply(onText) else null
            val body = if (decoder == null) onText else decoder::append
            val envelope = if (request?.output?.main?.isNotEmpty() == true) ReplyEnvelope(body) else null
            val log = requestLog()
            var trace: RequestTrace? = null
            val endUpdate = if (request != null) beginReply(this@Conversation) else null
            endLiveReply = endUpdate
            try {
                if (request == null) {
                    role.streamSimulatedReply(userMessage?.text.orEmpty(), onText)
                } else {
                    val effort = request.config.thinking.chatEffort
                    val chatClient = if (log == null) client else client.withDiagnostics {
                        val main = request.uiDecision?.attach(it) ?: it
                        trace = request.agentDetail?.let { detail ->
                            val overview = Json.parseToJsonElement(main.overview).jsonObject
                            main.copy(overview = JsonObject(overview + ("chatAgent" to JsonPrimitive(detail))).toString())
                        } ?: main
                    }
                    chatClient.stream(
                        request.service, request.config, request.parts, library.retries,
                        onSent = { if (replacing == null) recordRequest(branch, parentId, request) },
                        onText = if (envelope == null) body else envelope::append,
                        effort = effort,
                        onReasoning = if (effort == Effort.None) null else { delta -> appendReasoning(stream, delta) }
                    )
                }
                val blocks = envelope?.finish().orEmpty()
                val payload = decoder?.finish()
                if (stream.awaitingFirstChunk) throw ChatFailure("未收到回复正文")
                // 插件停用或切换时只保留正文。
                val owner = structured?.takeIf { experience(this@Conversation) === it }?.extensionOwner
                trace?.overview?.takeIf { requestLog() === log }?.let {
                    val last = stream.messages.last()
                    stream.messages[stream.messages.lastIndex] = last.copy(
                        extensions = last.extensions + (DiagnosticsOwner to MessageExtension(last.contentRevision, it)))
                }
                if (request?.output != null && blocks.isNotEmpty()) {
                    val last = stream.messages.last()
                    val extra = replyExtensions?.extensions(this@Conversation, request.output, blocks, last.contentRevision).orEmpty()
                    if (extra.isNotEmpty()) stream.messages[stream.messages.lastIndex] = last.copy(extensions = last.extensions + extra)
                }
                if (replacing == null) {
                    finishReply(branch, owner, payload)
                } else {
                    val result = completedReply(stream.messages.last(), owner, payload, stopped = false)
                    if (result.text.isBlank()) throw ChatFailure("未收到回复正文")
                    ensureActive()
                    if (!withContext(NonCancellable) { saveEdit(replacing, result, updateMemory = true) }) {
                        throw ChatFailure("保存失败，请重试")
                    }
                    branch.clearReplyTasks()
                    branch.error = null
                    replyId = result.id
                    if (request != null) recordRequest(branch, parentId, request)
                    clearReply(completed = true)
                    checkAfterReply(scope, branch)
                }
                request?.output?.let { output ->
                    replyExtensions?.completed(this@Conversation, branch, branch.messages.toList(), output, blocks, client)
                }
                if (request != null) onReplyCompleted(this@Conversation, branch, branch.messages.last(),
                    lastRequest?.takeIf { it.parts === request.parts })
                if (library.predictReply && branch == active && !inHistory && draft.isEmpty()) {
                    pendingPrediction = branch.messages.last()
                }
                if (variables) branch.tavernEvent("generation_ended", JsonPrimitive(branch.messages.size))
                if (storedTitle.isEmpty() && userMessage?.fromUser == true && !userMessage.hiddenFromPrompt) {
                    val first = branch.messages.indexOfFirst { it.fromUser && !it.hiddenFromPrompt }
                    val source = messageContext(branch.messages.toList(), branch)
                    // 先保存首行，生成标题时切换会话、退出或请求失败也能识别这段会话。
                    rename(firstLineTitle(source.path[first].text))
                    if (request != null) titleJob = scope.launch {
                        trackModelTask(coroutineContext.job)
                        val titleModel = library.fastModel(id, library.models[TaskModel.Title.slot]) ?: return@launch
                        val titleService = library.services[titleModel.serviceId]?.takeUnless { it.needsKey } ?: return@launch
                        val input = source.compact(first)
                        val reply = source.compact(source.path.lastIndex)
                        if (input.isBlank() && reply.isBlank()) return@launch
                        val result = client.generateTitle(titleService, titleModel, input, reply)
                        ensureActive()
                        storedTitle = result
                        store?.rename(id, result)
                    }
                }
            } catch (failure: ChatFailure) {
                pendingReasoning = ""
                if (replacing == null) handleFailure(branch, parentId, originalDraft, failure, firstSend)
                else notice = failure.hint
                if (variables) branch.tavernEvent("generation_stopped")
                clearReply()
                if (replacing == null && branch.messages.lastOrNull()?.interrupted == true) checkAfterReply(scope, branch)
            } finally {
                if (replacing != null && replacementStream === stream) clearReply()
                // 停止后旧请求可能仍在写诊断，不能关闭下一轮的实况。
                if (endLiveReply === endUpdate) closeLiveReply()
                // 正文出现前的错误按分支记录，成功或中断的回复按消息记录。
                if (log != null && requestLog() === log) trace?.let { log[id, replyId] = it }
            }
        }
    }

    private fun recordRequest(branch: Branch, userMessageId: Int, request: Request) {
        val scope = RequestScope(branch.id, request.preset, request.service.endpoint, request.config)
        val snapshot = RequestSnapshot(userMessageId, Clock.System.now().toEpochMilliseconds(), request.parts, scope)
        lastRequest = snapshot
        store?.request(id, snapshot)
    }

    private fun appendReasoning(branch: Branch, delta: String) {
        if (branch.awaitingFirstChunk) {
            if (pendingReasoning.isEmpty()) reasoningStart = TimeSource.Monotonic.markNow()
            pendingReasoning = if (delta.isEmpty()) "" else pendingReasoning + delta
            return
        }
        // 有些服务在正文开始后才发出完整的思考摘要，保留在同一条回复中。
        val last = branch.messages.last()
        val previous = last.reasoning()
        val thought = ReplyReasoning(previous?.text.orEmpty() + delta, previous?.seconds ?: 0)
        branch.messages[branch.messages.lastIndex] = last.copy(
            extensions = last.extensions + (ReasoningOwner to thought.extension(last.contentRevision)))
    }

    private fun appendReply(branch: Branch, userMessageId: Int, chunk: String, activations: List<String>,
                            replacing: ChatMessage?) {
        if (branch.awaitingFirstChunk) {
            // 首段落盘时先标记为中断，正常结束或主动停止时再清除。进程退出也能恢复已收到的正文。
            val revision = if (replacing == null) 0 else replacing.contentRevision + 1
            val events = buildMap {
                if (replacing?.hiddenFromPrompt == true) putAll(hiddenExtension(revision))
                if (activations.isNotEmpty()) put(BookEvents, MessageExtension(revision, JsonArray(activations.map(::JsonPrimitive)).toString()))
                if (pendingReasoning.isNotBlank()) {
                    val thought = ReplyReasoning(pendingReasoning, reasoningStart.elapsedNow().inWholeSeconds)
                    put(ReasoningOwner, thought.extension(revision))
                }
            }
            pendingReasoning = ""
            val first = ChatMessage(replacing?.id ?: nextMessageId++, userMessageId, fromUser = false, text = chunk,
                interrupted = true, contentRevision = revision, extensions = events, sentAt = replacing?.sentAt ?: messageTime())
            branch.awaitingFirstChunk = false
            branch.startReply(first)
            if (replacing != null) return
            if (status == ChatStatus.Draft) status = ChatStatus.Saved
            store?.saveBranch(id, branch, first)
        } else {
            val last = branch.messages.last()
            val updated = last.copy(text = last.text + chunk)
            branch.messages[branch.messages.lastIndex] = updated
            if (replacing == null) store?.updateReply(id, updated)
        }
    }

    private fun handleFailure(branch: Branch, userMessageId: Int, originalDraft: String?, failure: ChatFailure, firstSend: Boolean) {
        // 已有正文时保留中断标记。首段前失败则保留用户消息供重试，只有新输入超限才退回草稿。
        if (!branch.awaitingFirstChunk) return branch.endReply()
        // 等待首条回复期间可能已经另开草稿。此时保留原消息供重试。
        if (!failure.overLimit || originalDraft == null || (firstSend && hasDraft(role.id))) {
            branch.error = failure.hint
            return
        }
        branch.draftData = branch.messages.removeAt(branch.messages.lastIndex).extension(TurnData)
        branch.awaitingFirstChunk = false
        // 等待期间用户可能已开始写下一条。
        branch.draft = if (branch.draft.isEmpty()) originalDraft else originalDraft + "\n" + branch.draft
        if (firstSend) status = ChatStatus.Draft
        store?.reject(id, branch, userMessageId, firstSend)
        if (active == branch) notice = failure.hint
    }
}
