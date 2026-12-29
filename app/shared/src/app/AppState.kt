package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.library.PredictionTiming
import io.github.kineks0_0.luminaweave.domain.library.item
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.app.plugins.DeveloperPlugins
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernRuntime
import io.github.kineks0_0.luminaweave.app.plugins.request.MvuAnalysis
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.app.plugins.request.PluginPreview
import io.github.kineks0_0.luminaweave.app.plugins.request.executeRequest
import io.github.kineks0_0.luminaweave.app.plugins.memory.extractMemory
import io.github.kineks0_0.luminaweave.app.plugins.memory.restoreMemory
import io.github.kineks0_0.luminaweave.data.local.backup.BackupSelection
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.backup.exportBackup
import io.github.kineks0_0.luminaweave.data.local.conversation.*
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.data.local.exchange.CardReadException
import io.github.kineks0_0.luminaweave.data.local.exchange.ChatArchive
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.library.*
import io.github.kineks0_0.luminaweave.data.local.model.*
import io.github.kineks0_0.luminaweave.data.local.plugin.readBuiltInPlugins
import io.github.kineks0_0.luminaweave.data.local.preset.assignPreset
import io.github.kineks0_0.luminaweave.data.local.preset.deletePreset
import io.github.kineks0_0.luminaweave.data.local.render.RenderStore
import io.github.kineks0_0.luminaweave.data.local.render.trimWebFrames
import io.github.kineks0_0.luminaweave.data.local.settings.pageHeight
import io.github.kineks0_0.luminaweave.data.local.settings.preference
import io.github.kineks0_0.luminaweave.data.local.settings.retries
import io.github.kineks0_0.luminaweave.data.local.settings.saveScanDepth
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.data.remote.OpenAIChatClient
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.data.remote.bundledCatalog
import io.github.kineks0_0.luminaweave.data.remote.downloadCatalog
import io.github.kineks0_0.luminaweave.data.remote.queryBalance
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.CardDialogue
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.RecompressionPlan
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.HistoryPageSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.readChatSnapshot
import io.github.kineks0_0.luminaweave.domain.chat.MessageEvents
import io.github.kineks0_0.luminaweave.domain.chat.messageTime
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreferences
import io.github.kineks0_0.luminaweave.domain.plugin.web.DefaultPageHeight
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.library.SummaryModel
import io.github.kineks0_0.luminaweave.domain.library.PredictionModel
import io.github.kineks0_0.luminaweave.domain.library.ImageModel
import io.github.kineks0_0.luminaweave.domain.library.OrganizationModel
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.library.LibraryDrafts
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryDraft
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.ui.render.RenderCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import kotlin.time.Clock

internal val UiScaleSteps = 80..125 step 5

class LiveGeneration internal constructor(
    val chatId: Int, val stop: () -> Unit, val characters: (() -> Int)? = null
)

internal enum class Appearance(val label: String) {
    System("跟随系统"), Light("浅色"), Dark("深色");

    fun isDark(systemDark: Boolean) = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }
}

internal enum class SendAnimation(val label: String) {
    Rise("上浮淡入"), Fly("从输入框飞入"), Pop("气泡弹出")
}

internal enum class StreamingAnimation(val label: String) {
    Fade("柔和渐现"), Typewriter("打字光标"), Pulse("呼吸圆点"), None("无动效"), Blur("模糊渐显")
}

internal enum class TavernPanelLayout(val label: String) {
    Floating("悬浮"), Fixed("固定在输入框上方"), Message("跟随消息"), Hidden("关闭显示")
}

internal enum class MemoryView(val label: String) {
    Reading("连续阅读"), Archive("分类档案"), Directory("目录浏览")
}

internal enum class StreamingFollow(val label: String) {
    Linear("A · 逐帧跟随"), Height("B · 消息高度动画"), Spring("C · 无回弹弹簧")
}

/** 管理导航、会话列表和共享资料。各会话的分支和生成任务由 [Conversation] 独立维护。 */
internal class AppState(
    showWelcome: Boolean,
    private val store: ChatStore? = null,
    client: ChatClient = ChatCompletions,
    private val requestDirectory: java.io.File? = null
) : ViewModel() {
    var requestLog by mutableStateOf<RequestLog?>(null)
        private set
    private val client = if (client === ChatCompletions) OpenAIChatClient(log = { requestLog }) else client
    var beginModelTask: (() -> () -> Unit)? = null
    var beginLiveGeneration: ((LiveGeneration) -> (Boolean) -> Unit)? = null

    private fun beginReply(chat: Conversation): ((Boolean) -> Unit)? {
        val branch = chat.replacementStream ?: chat.generatingBranch ?: return null
        return beginLiveGeneration?.invoke(LiveGeneration(chat.id, chat::stop) {
            if (branch.awaitingFirstChunk) 0 else branch.messages.last().text.length
        })
    }

    private fun trackModelTask(job: Job) {
        val finish = beginModelTask?.invoke() ?: return
        job.invokeOnCompletion {
            // 将释放排在正文和标题的最后一次数据库写入之后。
            if (store == null) finish() else store.writer.enqueue(onFailure = finish) { finish() }
        }
    }

    var startup by mutableStateOf<StartupState>(if (store == null) StartupState.Ready else StartupState.Loading)
        private set
    // 打开会话会将它移到首位，与数据库按最近访问时间恢复的顺序一致。
    val chats = mutableStateListOf<Conversation>()
    val renderStore = store?.let { RenderStore(it.writer) }
    val renderCache = RenderCache(renderStore)
    val events = MessageEvents()
    val plugins = DeveloperPlugins(store, events, chats, viewModelScope)
    val art = Artwork(store)
    val imageTasks = ImageTasks(this, viewModelScope, this.client, ::trackModelTask)
    val tavern = TavernRuntime(this, store, this.client)
    val mvu = MvuAnalysis(this, viewModelScope, this.client)

    private fun completed(chat: Conversation, branch: Branch, message: ChatMessage,
                          snapshot: RequestSnapshot?) {
        mvu.completed(chat, branch, message)
        imageTasks.completed(chat, branch, message, snapshot)
    }
    val updates = UpdateChecker(store)
    private var nextChatId = 1
    var exportingChat by mutableStateOf<Conversation?>(null)
    var renamingChat by mutableStateOf<Conversation?>(null)
    var deletingChat by mutableStateOf<Conversation?>(null)
    val persistent get() = store != null
    suspend fun shelfPage(kind: Kind, query: String, preferred: String?, limit: Int) =
        store?.writer?.awaitResult { library().shelf(kind.name, query, preferred, limit) }

    suspend fun sessionPage(query: String, role: String?, limit: Int) =
        store?.writer?.awaitResult { conversations().sessions(query, role, limit) }

    val sessions by derivedStateOf { chats.filter { it.status == ChatStatus.Saved } }
    private var choosingRole by mutableStateOf(false)
    val currentOrNull get() = chats.firstOrNull()?.takeUnless { choosingRole || it.status == ChatStatus.Hidden }
    val current get() = checkNotNull(currentOrNull)
    val storageErrorTrace get() = store?.errorTrace
    val operationFailed get() = storageErrorTrace != null && !storageFailed
    fun dismissStorageError() { store?.dismissError() }
    val presetSaveFailed get() = store?.presetSaveFailed == true
    val storageFailed get() = store?.failed == true
    val savingPreset get() = store?.savingPreset == true
    var tab by mutableStateOf(Tab.Chat)
    var showingConversation by mutableStateOf(false)
    var panel by mutableStateOf(if (showWelcome) Panel.Welcome else null)
    var previewSource: Int? = null
    var library by mutableStateOf(LibraryData())
        private set
    val modelReady get() = current.id in library.models
    val modelName get() = library.modelLabel(library.models[current.id]) ?: "配置模型"
    var editingService by mutableStateOf<ChatService?>(null)
    var editingModel by mutableStateOf<ChatModel?>(null)
    var initialServiceId: String? = null
        private set
    var deleting by mutableStateOf<LibraryItem?>(null)
    var saving by mutableStateOf(false)
        private set
    private var navigation by mutableStateOf(true)
    val developerMode get() = requestLog != null
    fun changeRequestTimeInMs(enabled: Boolean) {
        library.requestTimeInMs = enabled
        store?.preference("requestTimeInMs", enabled)
    }

    fun changeDeveloperMode(enabled: Boolean) {
        if (developerMode == enabled) return
        requestLog?.close()
        requestLog = if (enabled) RequestLog(requestDirectory) else null
        PluginLog.enable(enabled)
        store?.preference("developerMode", enabled)
    }
    var webPreferences by mutableStateOf(WebPreferences())
        private set

    fun changeWebPreferences(value: WebPreferences) {
        val old = webPreferences.values()
        val performanceChanged = webPreferences.performance != value.performance
        if (webPreferences.preview.enabled && !value.preview.enabled) tavern.frames.forget()
        if (value.preview.capacity < webPreferences.preview.capacity) {
            tavern.frames.trim(value.preview.capacity)
            store?.trimWebFrames(value.preview.capacity)
        }
        webPreferences = value
        value.values().forEach { (key, setting) ->
            if (old[key] != setting || (performanceChanged && key == "webPrewarm")) store?.preference(key, setting)
        }
    }

    var inlinePages by mutableStateOf(true)
        private set
    fun changeInlinePages(enabled: Boolean) {
        inlinePages = enabled
        store?.preference("inlinePages", enabled)
    }
    var restrictTavernNetwork by mutableStateOf(false)
        private set
    fun changeTavernNetworkRestriction(restricted: Boolean) {
        restrictTavernNetwork = restricted
        store?.preference("restrictTavernNetwork", restricted)
    }
    var pageHeight by mutableStateOf(DefaultPageHeight)
        private set
    fun changePageHeight(value: IntRange) {
        if (value.first < 1 || value.isEmpty()) return
        pageHeight = value
        store?.pageHeight(value)
    }
    var styles by mutableStateOf(AppearanceSettings())
        private set
    fun changeStyles(value: AppearanceSettings) {
        if (value == styles) return
        val old = styles.preferences()
        styles = value
        for ((name, setting) in value.preferences()) {
            if (setting != old[name]) store?.preference(name, setting)
        }
    }

    var appearance by mutableStateOf(Appearance.System)
        private set
    fun changeAppearance(value: Appearance) {
        appearance = value
        store?.preference("appearance", value.ordinal)
    }
    var sendAnimation by mutableStateOf(SendAnimation.Fly)
        private set
    fun changeSendAnimation(value: SendAnimation) {
        sendAnimation = value
        store?.preference("sendAnimation", value.ordinal)
    }
    var streamingAnimation by mutableStateOf(StreamingAnimation.Blur)
        private set
    fun changeStreamingAnimation(value: StreamingAnimation) {
        streamingAnimation = value
        store?.preference("streamingAnimation", value.ordinal)
    }
    var collapseReasoning by mutableStateOf(true)
        private set
    fun changeCollapseReasoning(enabled: Boolean) {
        collapseReasoning = enabled
        store?.preference("collapseReasoning", enabled)
    }
    var hideCompletedReasoning by mutableStateOf(false)
        private set
    fun changeHideCompletedReasoning(enabled: Boolean) {
        hideCompletedReasoning = enabled
        store?.preference("hideCompletedReasoning", enabled)
    }
    var smoothStreaming by mutableStateOf(true)
        private set
    fun changeSmoothStreaming(enabled: Boolean) {
        smoothStreaming = enabled
        store?.preference("smoothStreaming", enabled)
    }
    var tavernPanelLayout by mutableStateOf(TavernPanelLayout.Hidden)
        private set
    fun changeTavernPanelLayout(layout: TavernPanelLayout) {
        tavernPanelLayout = layout
        store?.preference("tavernPanelLayout", layout.ordinal)
    }
    var streamingFollow by mutableStateOf(StreamingFollow.Height)
        private set
    fun changeStreamingFollow(value: StreamingFollow) {
        streamingFollow = value
        store?.preference("streamingFollow", value.ordinal)
    }
    var uiScalePercent by mutableIntStateOf(100)
        private set
    fun changeUiScale(percent: Int) {
        if (percent !in UiScaleSteps) return
        uiScalePercent = percent
        store?.preference("uiScalePercent", percent)
    }
    var markdownImages by mutableStateOf(true)
        private set

    fun changeMarkdownImages(enabled: Boolean) {
        markdownImages = enabled
        store?.preference("markdownImages", enabled)
    }

    var followSystemFontScale by mutableStateOf(true)
        private set
    fun changeFollowSystemFontScale(enabled: Boolean) {
        followSystemFontScale = enabled
        store?.preference("followSystemFontScale", enabled)
    }
    var showChatRole by mutableStateOf(true)
        private set
    fun changeShowChatRole(enabled: Boolean) {
        showChatRole = enabled
        store?.preference("showChatRole", enabled)
    }
    var showChatModel by mutableStateOf(true)
        private set
    fun changeShowChatModel(enabled: Boolean) {
        showChatModel = enabled
        store?.preference("showChatModel", enabled)
    }
    var compactComposer by mutableStateOf(false)
        private set
    fun changeCompactComposer(enabled: Boolean) {
        compactComposer = enabled
        store?.preference("compactComposer", enabled)
    }
    var showComposerOptions by mutableStateOf(true)
        private set
    fun changeShowComposerOptions(enabled: Boolean) {
        showComposerOptions = enabled
        store?.preference("showComposerOptions", enabled)
    }
    var memoryView by mutableStateOf(MemoryView.Reading)
        private set
    fun changeMemoryView(view: MemoryView) {
        memoryView = view
        store?.preference("memoryView", view.ordinal)
    }
    var showNav: Boolean
        get() = navigation
        set(value) {
            navigation = value
            store?.preference("navigation", value)
        }
    var characterDraft by mutableStateOf<CharacterDraft?>(null)
    var bookId by mutableStateOf<String?>(null)
    var scriptOwner by mutableStateOf<ScriptOwner?>(null)
    var roleSearch by mutableStateOf("")
    var roleGrid by mutableStateOf(false)
        private set
    fun changeRoleGrid(enabled: Boolean) {
        roleGrid = enabled
        store?.preference("roleGrid", enabled)
    }
    val matchingRoles by derivedStateOf {
        val query = roleSearch.trim()
        if (query.isEmpty()) library.roles.toList()
        else library.roles.filter { it.title.contains(query, ignoreCase = true) }
    }
    var bookSearch by mutableStateOf("")
    private val bookRows by derivedStateOf { library.bookRows() }
    val matchingBooks by derivedStateOf {
        val query = bookSearch.trim()
        if (query.isEmpty()) bookRows else bookRows.filter { it.item.title.contains(query, ignoreCase = true) }
    }
    val defaultProfile by derivedStateOf { library.defaultPersona?.let { library.profiles[it] } }
    val otherProfiles by derivedStateOf {
        val main = defaultProfile?.id
        library.items.mapNotNull { if (it.kind == Kind.Persona && it.id != main) library.profiles[it.id] else null }
    }
    var roleDetail by mutableStateOf(Role.Assistant)
    var search by mutableStateOf("")
    var filter by mutableStateOf<Role?>(null)

    init {
        RequestLog.clearCache(requestDirectory)
        if (store == null) {
            library.seed()
            chats.add(newChat(library.roles.first()))
        } else {
            // 取消后，酒馆任务仍可能在同步读取历史分页，等它们退出再关闭 Room。
            viewModelScope.coroutineContext.job.invokeOnCompletion { store.close() }
        }
    }

    suspend fun restore() {
        if (store != null && startup != StartupState.Loading) return
        try {
            if (store == null) {
                plugins.loadFrontend()
                tavern.start(viewModelScope)
                if (plugins.installed.isEmpty()) plugins.installed.addAll(readBuiltInPlugins())
                return
            }
            restoreStartup(store)
            store.startup.mark("scripts-ready")
            tavern.start(viewModelScope)
            startup = StartupState.Ready
            store.startup.mark("state-ready")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 安全模式只能读取已经关闭的数据库，避免快照和恢复与后台写入交错。
            store?.close()?.join()
            val storage = store?.writer?.startupError
            if (storage == null) e.printStackTrace()
            startup = StartupState.Failed(if (storage != null) "无法读取本地数据" else "应用初始化失败", storage ?: e)
        }
    }

    private suspend fun restoreStartup(store: ChatStore) = coroutineScope {
        // 数据一到就解析当前预设，无需等待主线程完成首帧或恢复插图。
        val rules = launch(Dispatchers.Default) {
            val saved = store.loaded.await() ?: return@launch
            val chat = saved.chats.firstOrNull() ?: return@launch
            if (!saved.choosingRole && chat.status != ChatStatus.Hidden) {
                saved.library.settingsFor(saved.library.preset(chat.id)).scripts
            }
        }
        val frontend = launch(start = CoroutineStart.UNDISPATCHED) {
            plugins.loadFrontend()
            store.startup.mark("tavern-frontend")
        }
        store.display.await()?.let { display ->
            applyDisplay(display)
            startup = StartupState.DisplayReady
            store.startup.mark("display-applied")
        }
        val saved = store.loaded.await() ?: throw checkNotNull(store.writer.startupError)
        frontend.join()
        applySaved(saved, store)
        val chat = currentOrNull ?: return@coroutineScope
        withContext(Dispatchers.Default) {
            val helper = if (chat.tavernFrontend != null) launch { chat.role.tavernHelper } else null
            if (chat.variablesEnabled) chat.prepareTavernHistory()
            rules.join()
            readChatSnapshot { chat.prepareDisplay() }
            helper?.join()
            tavern.session?.prepareInput()
        }
    }

    private fun applyDisplay(display: ChatStore.Display) {
        navigation = display.showNav
        roleGrid = display.roleGrid
        memoryView = MemoryView.entries.getOrNull(display.memoryView) ?: MemoryView.Reading
        showChatRole = display.showChatRole
        showChatModel = display.showChatModel
        compactComposer = display.compactComposer
        showComposerOptions = display.showComposerOptions
        styles = display.styles
        appearance = Appearance.entries.getOrNull(display.appearance) ?: Appearance.System
        uiScalePercent = display.uiScalePercent.takeIf { it in UiScaleSteps } ?: 100
        followSystemFontScale = display.followSystemFontScale
        markdownImages = display.markdownImages
    }

    var pendingBackup by mutableStateOf<BackupTransfer?>(null)

    suspend fun exportData(
        groups: BackupSelection, output: java.io.OutputStream, includeKeys: Boolean = false, singleChat: Boolean = false
    ) = store?.exportBackup(groups, output, includeKeys, singleChat) == true

    suspend fun importData(backup: DataBackup, groups: BackupSelection, singleChat: Boolean = false): Boolean {
        if (store == null || saving || imageTasks.busy || chats.any { it.busy }) return false
        saving = true
        try {
            val (display, saved) = backup.restore(store, groups, singleChat) ?: return false
            opening?.cancel()
            chats.forEach { it.cancelTasks() }
            chats.clear()
            filter = null
            applyDisplay(display)
            applySaved(saved, store)
            return true
        } finally {
            saving = false
        }
    }

    private suspend fun applySaved(saved: ChatStore.Saved, store: ChatStore) {
        art.restore()
        choosingRole = saved.choosingRole
        library = saved.library
        updates.restore(saved.updates)
        tavern.scopes.putAll(saved.tavernScopes)
        requestLog?.close()
        requestLog = if (saved.developerMode) RequestLog(requestDirectory) else null
        PluginLog.enable(developerMode)
        webPreferences = saved.webPreferences
        tavern.frames.restore(saved.webFrames)
        inlinePages = saved.inlinePages
        restrictTavernNetwork = saved.restrictTavernNetwork
        pageHeight = saved.pageHeight
        sendAnimation = SendAnimation.entries.getOrNull(saved.sendAnimation) ?: SendAnimation.Fly
        streamingAnimation = StreamingAnimation.entries.getOrNull(saved.streamingAnimation) ?: StreamingAnimation.Blur
        collapseReasoning = saved.collapseReasoning
        hideCompletedReasoning = saved.hideCompletedReasoning
        smoothStreaming = saved.smoothStreaming
        tavernPanelLayout = TavernPanelLayout.entries.getOrNull(saved.tavernPanelLayout) ?: TavernPanelLayout.Hidden
        streamingFollow = StreamingFollow.entries.getOrNull(saved.streamingFollow) ?: StreamingFollow.Height
        if (saved.initial) {
            chats.add(newChat(library.roles.first()))
            store.insert(chats)
        } else {
            nextChatId = (saved.chats.maxOfOrNull { it.id } ?: 0) + 1
            val nextIds = saved.nativeSettings.filter { it.plugin == "host:chat" && it.name == "nextMessageId" }
                .associate { it.chat to it.value.toInt() }
            chats.addAll(saved.chats.map { restoreChat(it, nextIds[it.id] ?: 1) })
            if (panel != Panel.DataTransfer) panel = null
        }
        plugins.restore(saved)
    }

    private fun restoreChat(chat: SavedChat, nextId: Int) = Conversation(
        nextId = nextId,
        id = chat.id,
        initialRole = chat.role,
        title = chat.title,
        time = chat.time,
        paths = chat.paths,
        selectedBranchId = chat.selectedBranchId,
        store = store,
        client = client,
        library = library,
        events = events,
        trackModelTask = ::trackModelTask, beginReply = ::beginReply,
        node = chat.node,
        lastRequest = chat.lastRequest,
        pendingPreview = chat.pendingPreview, status = chat.status, hasDraft = ::hasDraft,
        experience = plugins::prompt, replyExtensions = plugins.native,
        syncTavern = tavern::sync, prepareTavern = tavern::prepareRequest,
        requestLog = { requestLog }, features = plugins::features, onReplyCompleted = ::completed
    )

    override fun onCleared() {
        requestLog?.close()
        PluginLog.enable(false)
    }

    private fun newChat(role: Role, openingIndex: Int = role.defaultOpening): Conversation {
        val opening = role.greeting(openingIndex, library.name(library.defaultPersona))
        val path = if (opening.isBlank()) emptyList() else listOf(ChatMessage(1, 0, false, opening, sentAt = messageTime()))
        val chosen = if (path.isEmpty()) -1 else role.openingIds[openingIndex]
        return createChat(role, "", "刚刚", listOf(Branch(1, path, opening = chosen)), status = ChatStatus.Draft)
    }

    internal fun createChat(role: Role, title: String, time: String, paths: List<Branch>, active: Int = 1,
                            status: ChatStatus = ChatStatus.Saved): Conversation {
        val id = nextChatId++
        library.presetIds[id] = library.preset(0).id
        library.defaultPersona?.let { library.personas[PersonaUse(id)] = it }
        library.defaultModel?.let { library.models[id] = it }
        return Conversation(id, role, title, time, paths, active, store, client, library, events, status = status, hasDraft = ::hasDraft,
            trackModelTask = ::trackModelTask, beginReply = ::beginReply,
            experience = plugins::prompt, replyExtensions = plugins.native, syncTavern = tavern::sync, prepareTavern = tavern::prepareRequest,
            requestLog = { requestLog }, features = plugins::features, onReplyCompleted = ::completed)
    }

    private var opening: Job? = null

    fun requestOpen(chat: Conversation) {
        opening?.cancel()
        opening = viewModelScope.launch { open(chat) }
    }

    fun copyChat(chat: Conversation) = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
        if (saving || chat.busy || chat !in sessions) return@launch
        opening?.cancel()
        opening = coroutineContext.job
        saving = true
        try {
            val id = nextChatId++
            val title = "${chat.title} 副本"
            val time = Clock.System.now().toEpochMilliseconds().toString()
            val artwork = art.copyRecords(chat.id, id)
            library.presetIds[chat.id]?.let { library.presetIds[id] = it }
            library.models[chat.id]?.let { library.models[id] = it }
            library.chatBooks[chat.id]?.let { library.chatBooks[id] = it }
            for ((use, persona) in library.personas.filterKeys { it.chat == chat.id }) {
                library.personas[use.copy(chat = id)] = persona
            }
            plugins.copyChat(chat.id, id)
            val saved = if (store != null) {
                // 切换会话只取消自动打开，已入队的副本仍要同步到列表。
                val result = withContext(NonCancellable) {
                    store.copyChat(chat, id, title, time, artwork)
                } ?: run {
                    forgetReferences(id)
                    return@launch
                }
                plugins.native.addSavedData(result.settings, result.operations)
                result.chat
            } else {
                val paths = chat.branches.map { branch ->
                    Branch(branch.id, branch.messages, branch.draft, branch.awaitingFirstChunk,
                        branch.visited, branch.opening, branch.position).apply {
                        draftData = branch.draftData
                        memoryVersion = branch.memoryVersion
                        previousMemoryVersion = branch.previousMemoryVersion
                        summaries.addAll(branch.summaries)
                    }
                }
                SavedChat(id, chat.role, title, time, paths, chat.active.id, chat.historyPosition,
                    chat.lastRequest, null, ChatStatus.Saved)
            }
            art.addRecords(artwork)
            val copy = restoreChat(saved, chat.nextMessageId)
            chats.add(copy)
            if (isActive) open(copy)
        } finally {
            saving = false
        }
    }

    suspend fun loadHistory(chat: Conversation): Boolean {
        if (chat.historyLoaded) {
            chat.messages.lastOrNull()?.page?.preload()
            return true
        }
        val history = store?.history(chat.id, chat.role, chat.active.id, chat.historyPosition) ?: return false
        chat.restoreHistory(history.paths, history.lastRequest)
        return true
    }

    suspend fun open(chat: Conversation) {
        if (!loadHistory(chat) || chat !in chats) return
        withContext(Dispatchers.Default) {
            if (chat.tavernFrontend != null) launch { chat.role.tavernHelper }
            chat.scripts
            if (chat.branches.size > 1) chat.tree
            if (readChatSnapshot { chat.messages.size } <= HistoryPageSize) {
                val _ = chat.role.openings.size
            }
        }
        if (chat !in chats) return
        selectChat(chat)
        if (chat.variablesEnabled) chat.prepareTavernHistory()
    }

    private fun selectChat(chat: Conversation) {
        currentOrNull?.takeIf { it !== chat }?.releasePages()
        if (choosingRole) {
            choosingRole = false
            store?.preference("choosingRole", false)
        }
        showingConversation = true
        chat.time = Clock.System.now().toEpochMilliseconds().toString()
        chats.remove(chat)
        chats.add(0, chat)
        store?.open(chat.id, chat.time)
        plugins.open(chat)
        tab = Tab.Chat
        bookId = null
        panel = null
    }

    val frequentRoles by derivedStateOf {
        (library.pinned + sessions.map { it.role } + library.roles).distinctBy { it.id }
    }

    fun togglePin(role: Role) {
        val pinned = role !in library.pinned
        if (pinned) library.pinned.add(role) else library.pinned.remove(role)
        store?.pin(role, pinned)
    }

    suspend fun deleteChat(chat: Conversation) = deleteSelection(listOf(chat))

    suspend fun deleteSelection(
        selected: List<Conversation> = emptyList(),
        roles: List<Role> = emptyList(),
        replacement: Role? = null
    ): Boolean {
        if (saving || roles.any { it !in library.roles } || selected.any { it !in chats }) return false
        if (replacement != null && (replacement in roles || replacement !in library.roles)) return false
        val related = chats.filter { it.role in roles }
        if ((selected + related).any { it.busy }) return false
        val removed = (selected + related.filter { replacement == null || it.status == ChatStatus.Draft }).toSet()
        saving = true
        try {
            val empty = removed.any { it.status == ChatStatus.Saved } && sessions.all { it in removed }
            val next = chats.firstOrNull { it !in removed && it.status != ChatStatus.Hidden }
            if (next != null && !loadHistory(next)) return false
            if (store?.deleteSelection(removed.map { it.id }, roles.map { it.item }, replacement?.item, empty) == false) return false
            if (empty) choosingRole = true
            chats.removeAll(removed)
            for (chat in removed) {
                chat.cancelTasks()
                requestLog?.removeChat(chat.id)
                forgetReferences(chat.id)
            }
            for (role in roles) {
                art.forget("role", role.id)
                library.remove(role.item, replacement?.item, chats)
                if (filter?.id == role.id) filter = null
                if (roleDetail.id == role.id) roleDetail = library.roles.firstOrNull() ?: Role.Assistant
            }
            deletingChat = null
            deleting = null
            return true
        } finally {
            saving = false
        }
    }

    suspend fun storageUsage() = store?.usage()

    suspend fun clearFrames() = tavern.frames.clear()

    suspend fun reclaimSpace() = store?.reclaim() == true

    suspend fun removeArtImages(ids: Set<String>): Boolean {
        if (saving || imageTasks.busy) return false
        saving = true
        return try { art.removeImages(ids) } finally { saving = false }
    }

    suspend fun removeImages(items: List<LibraryItem>): Boolean {
        if (saving) return false
        saving = true
        try {
            if (store?.removeImages(items) == false) return false
            for (item in items) when (item.kind) {
                Kind.Character -> {
                    val role = library.role(item.id).copy(avatar = null)
                    library.saveRole(role)
                    syncRole(role)
                }
                Kind.Persona -> library.profiles[item.id] = library.profiles.getValue(item.id).copy(avatar = null)
                Kind.Book -> library.worldBooks[item.id] = library.book(item).copy(cover = null)
                Kind.Model -> Unit
            }
            return true
        } finally {
            saving = false
        }
    }

    private fun forgetReferences(chatId: Int) {
        plugins.forget(chatId)
        imageTasks.forget(chatId)
        tavern.pageSizes.forget(chatId)
        tavern.frames.forget(chatId)
        library.chatBooks.remove(chatId)
        library.presetIds.remove(chatId)
        library.models.remove(chatId)
        library.personas.keys.removeAll { it.chat == chatId }
    }

    fun confirmDeleteChat() {
        val chat = deletingChat ?: return
        viewModelScope.launch { deleteChat(chat) }
    }

    fun show(role: Role) {
        roleDetail = role
        panel = Panel.Role
    }

    var importError by mutableStateOf<CardReadException?>(null)

    fun importCharacter(bytes: ByteArray?) {
        if (bytes == null) {
            importError = CardReadException("无法读取所选文件")
            return
        }
        viewModelScope.launch {
            try {
                characterDraft = withContext(Dispatchers.Default) { readCharacterCard(bytes) }
            } catch (e: CardReadException) {
                importError = e
            }
        }
    }

    private fun linkedBooks(role: Role) = library.books.filter { it.first.id == role.id }.map { it.second }

    fun characterFor(role: Role) = CharacterDraft(role, linkedBooks(role))

    suspend fun askCard(dialogue: CardDialogue, role: Role, editing: Boolean, input: String) =
        dialogue.ask(client, library, role, editing, input)

    fun editCharacter(role: Role) {
        val name = library.drafts(role.id).name
        characterDraft = characterFor(if (name == null) role else role.copy(title = name))
    }

    suspend fun saveCharacter(
        draft: CharacterDraft, startChat: Boolean, keepEditing: Boolean = false, draftName: String? = null
    ): Boolean {
        val previous = library.roles.firstOrNull { it.id == draft.role.id }
        val related = chats.filter { it.role.id == draft.role.id }
        val role = draft.versioned(previous, related.flatMap { it.branches }.map { it.opening }.toSet())
        if (saving || role.title.isBlank()) return false
        if (library.suggestName(Kind.Character, role.title, role.id) != role.title) return false
        draft.book?.let { if (it.title.isBlank() || library.suggestName(Kind.Book, it.title) != it.title) return false }
        saving = true
        try {
            val drafts = LibraryDrafts(name = draftName)
            // 保留未变更的关联顺序，世界书用首个关联角色的头像作为默认封面。
            val changedBooks = draft.bookIds.takeUnless { it == linkedBooks(role) }
            if (store?.saveCharacter(draft.copy(role = role), drafts, changedBooks) == false) return false
            draft.allowCardScripts?.let { plugins.applyCardPermission(role.id, it) }
            library.drafts[role.id] = drafts
            draft.artReferences?.let { art.setRefs(role.id, it) }
            library.saveRole(role, changedBooks, draft.book)
            syncRole(role)
            if (!keepEditing) characterDraft = null
            else if (role.openingIds != draft.role.openingIds) {
                val current = characterDraft
                if (current?.role?.id == role.id && current.role.openingIds == draft.role.openingIds) {
                    characterDraft = current.copy(role = current.role.copy(openingIds = role.openingIds))
                }
            }
            if (startChat) start(role)
            return true
        } finally {
            saving = false
        }
    }

    suspend fun saveScriptTrees(role: Role, trees: kotlinx.serialization.json.JsonArray): Boolean {
        if (role.tavernHelper.trees == trees) return true
        val updated = role.withScriptTrees(trees)
        if (updated == role) return true
        if (store?.saveCharacter(CharacterDraft(updated), library.drafts(role.id), null) == false) return false
        library.saveRole(updated)
        syncRole(updated)
        return true
    }

    private fun syncRole(role: Role) {
        for (chat in chats) if (chat.role.id == role.id) chat.role = role
        if (filter?.id == role.id) filter = role
        if (roleDetail.id == role.id) roleDetail = role
    }

    private fun roleDraft(id: String) = chats.firstOrNull { it.role.id == id && it.status == ChatStatus.Draft }
    private fun hasDraft(id: String) = roleDraft(id) != null

    fun start(role: Role, openingIndex: Int = role.defaultOpening) {
        val draft = roleDraft(role.id)
        if (draft == null) return start(newChat(role, openingIndex))
        opening?.cancel()
        fun resume() {
            if (!draft.busy && draft.branches.all { it.draft.isEmpty() }) {
                val id = draft.id
                val preset = library.preset(0).id
                val model = library.defaultModel
                val persona = library.defaultPersona
                library.presetIds[id] = preset
                if (model == null) library.models.remove(id) else library.models[id] = model
                val use = PersonaUse(id)
                if (persona == null) library.personas.remove(use) else library.personas[use] = persona
                store?.refreshDefaults(id, preset, model, persona)
                draft.selectOpening(if (role.openings[openingIndex].isBlank()) -1 else role.openingIds[openingIndex])
            }
            selectChat(draft)
        }
        if (draft.historyLoaded) resume()
        else opening = viewModelScope.launch { if (loadHistory(draft) && draft in chats) resume() }
    }

    fun importChat(role: Role, archive: ChatArchive, user: String? = null) {
        start(createChat(role, archive.title, "刚刚", archive.importBranches(user), archive.active))
    }

    private fun start(chat: Conversation) {
        store?.insert(listOf(chat))
        opening?.cancel()
        selectChat(chat)
    }

    suspend fun listModels(service: ChatService) = client.models(service)

    fun refreshBalance(service: ChatService, force: Boolean = false) {
        val balance = service.balance ?: return
        viewModelScope.launch { balance.refresh(force) { service.queryBalance() } }
    }

    fun changeTokenUnit(unit: TokenUnit) {
        library.tokenUnit = unit
        store?.preference("tokenUnit", unit.ordinal)
    }

    var catalog by mutableStateOf<ModelCatalog?>(null)
        private set
    var catalogStatus by mutableStateOf("")
        private set
    var updatingCatalog by mutableStateOf(false)
        private set

    suspend fun loadCatalog() {
        if (catalog != null) return
        val cached = store?.writer?.awaitResult { models().catalog() }
        val loaded = if (cached == null) bundledCatalog() else withContext(Dispatchers.Default) { ModelCatalog(cached) }
        if (catalog == null) catalog = loaded
    }

    fun refreshCatalog() {
        if (updatingCatalog) return
        updatingCatalog = true
        viewModelScope.launch {
            try {
                val (models, data) = downloadCatalog()
                if (store?.saveCatalog(data) == false) {
                    catalogStatus = "保存失败"
                    return@launch
                }
                catalog = models
                catalogStatus = "已更新"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                catalogStatus = "更新失败，沿用本地数据"
            } finally {
                updatingCatalog = false
            }
        }
    }

    suspend fun runPluginRequest(preview: PluginPreview): String {
        check(current === preview.chat) { "会话已切换，请重新预览。" }
        return plugins.executeRequest(preview, client)
    }

    fun openServices(id: String? = null) {
        initialServiceId = id
        panel = Panel.Services
    }

    fun updateService(service: ChatService) {
        library.services[service.id] = service
        store?.updateService(service)
    }

    suspend fun deleteService(id: String): Boolean {
        if (saving || id !in library.services || library.hasModels(id)) return false
        saving = true
        try {
            if (store?.deleteService(id) == false) return false
            library.services.remove(id)
            return true
        } finally {
            saving = false
        }
    }

    fun editService(service: ChatService? = null, model: ChatModel? = null) {
        editingService = service
        editingModel = model
        panel = Panel.Service
    }

    fun setChatEffort(id: String, level: Effort?) {
        val model = library.configs.getValue(id)
        if (model.thinking.chat == level) return
        val settings = model.thinking.copy(chat = level)
        library.configs[id] = model.copy(thinking = settings)
        store?.updateThinking(id, settings)
    }

    fun configureModel(item: LibraryItem = demoModel, service: ChatService? = null, config: ChatModel? = null) {
        configureModels(service, listOf(item to config), item.id)
    }

    suspend fun editModel(draft: ModelDraft): Boolean {
        val model = draft.model
        val item = model.item(draft.displayName)
        val index = library.items.indexOfFirst { it.id == model.id }
        if (index < 0) return false
        val removed = library.affectedUses(model)
        if (store?.editModel(item, model, removed) == false) return false
        library.items[index] = item
        library.configs[model.id] = model
        for (slot in removed) library.models.remove(slot)
        return true
    }

    val setsDefaultModel get() = library.defaultModel == null ||
        panel == Panel.Model || (tab == Tab.Settings && panel == Panel.Service)

    fun configureModels(service: ChatService?, entries: List<Pair<LibraryItem, ChatModel?>>, selectedId: String) {
        val setDefault = setsDefaultModel
        if (service != null) library.services[service.id] = service
        for ((item, model) in entries) {
            if (model != null) library.configs[model.id] = model
            val index = library.items.indexOfFirst { it.id == item.id }
            if (index < 0) library.items.add(item) else library.items[index] = item
        }
        val assignments = mutableMapOf<Int, String?>()
        for (slot in library.invalidModelUses()) assignments[slot] = null
        if (selectedId == demoModel.id || library.textModel(selectedId) != null) {
            if (setDefault) assignments[0] = selectedId
            if (tab != Tab.Settings && currentOrNull != null) {
                assignments[current.id] = selectedId
                current.notice = null
            }
        }
        if (library.imageModel == null) {
            entries.firstOrNull { it.second?.modalities?.draw == true }?.let { assignments[ImageModel] = it.first.id }
        }
        for ((slot, id) in assignments) {
            if (id == null) library.models.remove(slot) else library.models[slot] = id
        }
        store?.configureModels(assignments, service, entries)
        editingService = null
        editingModel = null
    }

    fun retryCount(value: Int) {
        library.retries = value
        store?.retries(value)
    }

    suspend fun savePersona(
        profile: Persona, asDefault: Boolean = false,
        bookIds: List<String> = library.personaBooks[profile.id].orEmpty()
    ): Boolean {
        return saveItem(profile.item, { it.savePersona(profile, asDefault, bookIds) }) {
            library.profiles[profile.id] = profile
            library.personaBooks[profile.id] = bookIds
            if (asDefault) library.personas[PersonaUse(0)] = profile.id
        }
    }

    suspend fun saveBook(
        book: WorldBook, owners: Set<String> = library.owners(book.id),
        global: Boolean = book.id in library.globalBooks, drafts: LibraryDrafts = library.drafts(book.id)
    ): Boolean {
        val item = LibraryItem(book.id, Kind.Book, book.title)
        val previous = library.owners(book.id)
        val added = owners - previous
        val removed = previous - owners
        return saveItem(item, { it.saveBook(book, added, removed, global, drafts) }) {
            library.drafts[book.id] = drafts
            library.worldBooks[book.id] = book
            if (!global) library.globalBooks.remove(book.id)
            else if (book.id !in library.globalBooks) library.globalBooks.add(book.id)
            library.books.removeAll { it.second == book.id && it.first.id in removed }
            for (id in added) library.books.add(library.role(id) to book.id)
        }
    }

    private val entryWrites = Mutex()

    suspend fun saveEntry(id: String, index: Int, draft: EntryDraft?): Boolean = entryWrites.withLock {
        val book = library.book(id)
        val drafts = library.drafts(id)
        if (draft == null && index in book.entries.indices) {
            val entries = book.entries.toMutableList().apply { removeAt(index) }
            return saveBook(book.copy(entries = entries), drafts = drafts.withoutEntry(index))
        }
        if (draft == null || draft.issue != null) {
            val next = if (draft == null) drafts.withoutEntry(index)
                else drafts.copy(entries = drafts.entries + (index to draft))
            if (store?.writer?.commit { library().replaceDrafts(id, next) } == false) return false
            library.drafts[id] = next
            return true
        }
        val position = minOf(index, book.entries.size)
        writeEntry(book, position, draft.value, drafts.publish(index, position))
    }

    private suspend fun writeEntry(book: WorldBook, index: Int, entry: WorldEntry, drafts: LibraryDrafts): Boolean {
        val entries = book.entries.toMutableList()
        if (index == entries.size) entries.add(entry) else entries[index] = entry
        val updated = book.copy(entries = entries)
        val changed = drafts.takeUnless { it == library.drafts(book.id) }
        return saveItem(LibraryItem(book.id, Kind.Book, book.title), {
            it.saveEntry(updated, index, book.entries.getOrNull(index), changed)
        }) {
            library.worldBooks[book.id] = updated
            if (changed != null) library.drafts[book.id] = changed
        }
    }

    suspend fun toggleEntry(id: String, index: Int, enabled: Boolean): Boolean = entryWrites.withLock {
        val book = library.book(id)
        val entry = book.entries[index].copy(enabled = enabled)
        if (entry.unsupported != null || enabled && EntryDraft(entry).issue != null) return false
        val drafts = library.drafts(id)
        val pending = drafts.entries[index]
        val next = if (pending == null) drafts else drafts.copy(entries = drafts.entries +
            (index to pending.copy(entry = pending.entry.copy(enabled = enabled))))
        writeEntry(book, index, entry, next)
    }

    fun updateChatBooks(selection: ChatBooks) {
        val id = current.id
        library.chatBooks[id] = selection
        store?.assignChatBooks(id, selection)
    }

    private suspend fun saveItem(
        item: LibraryItem, write: suspend (ChatStore) -> Boolean, update: () -> Unit
    ): Boolean {
        if (saving || item.title.isBlank() || library.suggestName(item.kind, item.title, item.id) != item.title) return false
        saving = true
        try {
            if (store != null && !write(store)) return false
            val index = library.items.indexOfFirst { it.id == item.id }
            if (index < 0) library.items.add(item) else library.items[index] = item
            update()
            return true
        } finally {
            saving = false
        }
    }

    fun selectPreset(preset: PromptPreset, asDefault: Boolean = false) {
        val chat = if (asDefault) 0 else current.id
        library.presetIds[chat] = preset.id
        store?.assignPreset(chat, preset)
    }

    fun updatePreset(preset: PromptPreset, settings: PromptSettings) {
        library.settings[preset.id] = lazyOf(settings)
        store?.savePreset(preset, settings)
    }

    suspend fun savePresetEdit(preset: PromptPreset, settings: PromptSettings): Boolean {
        if (store?.savePreset(preset, settings)?.await() == false) return false
        library.settings[preset.id] = lazyOf(settings)
        return true
    }

    fun copyPreset(source: PromptPreset, title: String) = addPreset(title, library.settingsFor(source))

    fun addPreset(title: String, settings: PromptSettings): PromptPreset {
        val preset = PromptPreset(kotlin.uuid.Uuid.random().toString(), title)
        library.presets.add(preset)
        updatePreset(preset, settings)
        selectPreset(preset, asDefault = true)
        return preset
    }

    fun renamePreset(preset: PromptPreset, title: String) {
        val renamed = preset.copy(title = title)
        library.presets[library.presets.indexOf(preset)] = renamed
        updatePreset(renamed, library.settingsFor(preset))
    }

    suspend fun deletePreset(preset: PromptPreset): Boolean {
        if (preset in PromptPreset.builtIns || saving) return false
        saving = true
        try {
            if (store?.deletePreset(preset) == false) return false
            library.presetIds.filterValues { it == preset.id }.keys.forEach { library.presetIds[it] = PromptPreset.Standard.id }
            library.settings.remove(preset.id)
            library.presets.remove(preset)
            return true
        } finally {
            saving = false
        }
    }

    fun updateScripts(value: List<RegexScript>, owner: ScriptOwner = ScriptOwner.Global) {
        when (owner.source) {
            ScriptSource.Global -> library.globalScripts = value
            ScriptSource.Character -> {
                val role = library.role(owner.id).copy(scripts = value)
                library.saveRole(role)
                syncRole(role)
            }
            ScriptSource.Preset -> {
                val preset = library.presets.first { it.id == owner.id }
                updatePreset(preset, library.settingsFor(preset).copy(scriptOverrides = value))
                return
            }
        }
        store?.saveScripts(owner.id, value)
    }

    fun setScriptEnabled(group: Conversation.ScriptGroup, script: RegexScript, enabled: Boolean, local: Boolean = false) {
        val key = group.key(script)
        if (local) {
            if (enabled == script.enabled) current.scriptOverrides.remove(key)
            else current.scriptOverrides[key] = enabled
            return
        }
        current.scriptOverrides.remove(key)
        val rules = group.rules.map { if (it.id == script.id) it.copy(enabled = enabled) else it }
        updateScripts(rules, group.owner)
    }

    fun updateRecursion(value: Int) {
        library.recursionSteps = value
        store?.preference("recursionSteps", value)
    }

    fun updateBookBudget(value: Int) {
        library.bookBudget = value
        store?.preference("bookBudget", value)
    }

    fun allowAgentBooks(enabled: Boolean) {
        library.allowAgentBooks = enabled
        store?.preference("allowAgentBooks", enabled)
    }

    fun updateScanDepth(depth: Int) {
        library.scanDepth = depth
        store?.saveScanDepth(depth)
    }

    fun predictReply(enabled: Boolean) {
        library.predictReply = enabled
        store?.preference("predictReply", enabled)
    }

    fun changeSendCandidate(enabled: Boolean) {
        library.sendCandidate = enabled
        store?.preference("sendCandidate", enabled)
    }

    fun changePredictionTiming(timing: PredictionTiming) {
        library.predictionTiming = timing
        store?.preference("predictionTiming", timing.ordinal)
    }

    fun predictSuffix(enabled: Boolean) {
        library.predictSuffix = enabled
        store?.preference("predictSuffix", enabled)
    }

    fun predictionDelay(ms: Int) {
        library.predictionDelay = ms
        store?.preference("predictionDelay", ms)
    }

    fun selectImageModel(id: String) = selectTaskModel(ImageModel, id)

    fun selectPredictionModel(id: String?) = selectTaskModel(PredictionModel, id)

    fun selectSummaryModel(id: String?) = selectTaskModel(SummaryModel, id)

    fun selectOrganizationModel(id: String?) = selectTaskModel(OrganizationModel, id)

    fun selectTaskModel(slot: Int, id: String?) {
        if (id != null && !library.supportsTask(slot, id)) return
        if (id == null) library.models.remove(slot) else library.models[slot] = id
        store?.assignTaskModel(slot, id)
    }

    fun retryCompression(useChat: Boolean = false) {
        current.memory.retry(viewModelScope, current.active, useChat)
    }

    fun compress(keep: Int) = current.compress(viewModelScope, keep)

    var memoryMessage: Int? = null
        private set
    var memorySummary: MemorySummary? = null
        private set

    fun showMemory(message: Int? = null, summary: MemorySummary? = null) {
        memoryMessage = message
        memorySummary = summary
        panel = Panel.Memory
    }

    fun extractMemory(range: IntRange) {
        val chat = current
        viewModelScope.launch { plugins.native.extractMemory(chat, range, client) }
    }

    fun rebuildMemory() {
        val chat = current
        viewModelScope.launch { plugins.native.extractMemory(chat, chat.messages.indices, client, rebuild = true) }
    }

    fun restoreMemory() {
        val chat = current
        viewModelScope.launch { plugins.native.restoreMemory(chat) }
    }

    fun recompress(plan: RecompressionPlan) {
        val chat = current
        viewModelScope.launch { chat.memory.recompress(plan) }
    }

    fun generateOverview() {
        val chat = current
        val branch = chat.active
        val at = chat.messages.size
        viewModelScope.launch { chat.memory.generateOverview(branch, at) }
    }

    fun selectPersona(item: LibraryItem, asDefault: Boolean = false) {
        val use = if (asDefault) PersonaUse(0)
            else current.pendingPersona ?: PersonaUse(current.id, current.active.id, current.messages.lastOrNull()?.id ?: 0)
        library.personas[use] = item.id
        store?.assignPersona(use, item.id)
    }

    suspend fun delete(item: LibraryItem, replacement: LibraryItem? = null): Boolean {
        if (saving || item !in library.items) return false
        if (replacement == null) {
            if (item.requiresReplacementWhenUsed && library.impact(item, if (item.kind == Kind.Character) sessions else chats).isNotEmpty()) return false
        } else if (replacement == item || replacement.kind != item.kind || replacement !in library.items) {
            return false
        }
        if (item.kind == Kind.Character) {
            return deleteSelection(roles = listOf(library.role(item.id)), replacement = replacement?.let { library.role(it.id) })
        }
        saving = true
        try {
            if (store?.delete(item, replacement) == false) return false
            library.remove(item, replacement, chats)
            if (bookId == item.id) bookId = null
            deleting = null
            return true
        } finally {
            saving = false
        }
    }

    fun confirmDelete(replacement: LibraryItem?) {
        val item = deleting ?: return
        viewModelScope.launch { delete(item, replacement) }
    }

    fun retry() {
        if (modelReady) current.retry(viewModelScope) else panel = Panel.Model
    }

    fun replaceReply(message: ChatMessage) {
        if (modelReady) current.regenerate(viewModelScope, message, replace = true) else panel = Panel.Model
    }

    fun confirmDeleteMessage(message: ChatMessage, following: Boolean) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { deleteMessage(message, following) }
    }

    suspend fun deleteMessage(message: ChatMessage, following: Boolean = false): Boolean {
        val chat = current
        return chat.deleteMessage(message, following) { change ->
            plugins.native.remapMemory(chat, change) { rows, progress ->
                imageTasks.remapMessages(chat.id, change) { artwork ->
                    store?.deleteMessages(chat.id, change, artwork, rows, progress) != false
                }
            }
        }
    }

    fun regenerate(message: ChatMessage) {
        if (modelReady) current.regenerate(viewModelScope, message) else panel = Panel.Model
    }

    fun submit(onSent: (Int) -> Unit = {}) {
        when {
            current.canStop -> current.stop()
            current.busy -> return
            !modelReady -> panel = Panel.Model
            else -> current.send(viewModelScope, onSent)
        }
    }
}
