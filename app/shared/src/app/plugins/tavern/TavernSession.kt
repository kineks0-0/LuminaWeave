package io.github.kineks0_0.luminaweave.app.plugins.tavern

import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.conversation.preloadTavernHistory
import io.github.kineks0_0.luminaweave.data.local.conversation.prepareTavernHistory
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.readChatSnapshot
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.chat.StoppedReply
import io.github.kineks0_0.luminaweave.domain.signature
import io.github.kineks0_0.luminaweave.domain.library.BookSource
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import kotlin.uuid.Uuid
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.*
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.scripts
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.plugins.MvuSyntax
import io.github.kineks0_0.luminaweave.sdk.VariableInput
import io.github.kineks0_0.luminaweave.sdk.VariableMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlin.time.TimeSource
import kotlinx.serialization.json.*
import java.io.SequenceInputStream

private const val PanelWaitMillis = 1500L
private val profileAccess = Regex("SillyTavern|getChar(?:acter|Data)|RawCharacter|getPersona|TavernRegex|formatAsDisplayedMessage|ScriptTrees|ScriptInfo", RegexOption.IGNORE_CASE)
private val presetAccess = Regex("""\bgetPreset\b""")
private val requestHook = Regex("chat_completion_(?:settings|prompt)_ready|generate_after_data|injectPrompts|setExtensionPrompt", RegexOption.IGNORE_CASE)
private val bookAccess = Regex("(?:get|replace|update|set|create|delete|rebind)[a-z]*(?:worldbook|lorebook)|WorldInfo|RawCharacter|getCharacterBook", RegexOption.IGNORE_CASE)
private val swipeAccess = Regex("swipe|getChatMessages|SillyTavern", RegexOption.IGNORE_CASE)
private val macro = Regex("""\{\{(user|char|lastMessageId|lastMessage|lastUserMessage|lastCharMessage|messageId|getvar::([^{}]+))\}\}|<(user|char)>""", RegexOption.IGNORE_CASE)

// 后台按需编码。脚本页和同一轮的内嵌网页共用更新指令，首次加载还可共用 UTF-8 字节。
internal data class TavernSnapshot(
    private val data: JsonObject, private val analyzing: Boolean? = null, private val revision: Int = 0
) {
    val json get() = Json.encodeToString(if (analyzing == null) data else JsonObject(data + mapOf(
        "analyzing" to JsonPrimitive(analyzing), "revision" to JsonPrimitive(revision)
    )))
    val update by lazy { "window.__lwUpdate && window.__lwUpdate(JSON.parse(${Json.encodeToString(json)}))" }
    private val bytes by lazy { update.encodeToByteArray() }

    fun open(bootstrap: String) = SequenceInputStream(bootstrap.byteInputStream(), bytes.inputStream())
}

// 路径变化会让 Compose 重新检查依赖。各个快照按实际输入共用最近一次编码结果。
private fun <I, T : Any> cachedStateOf(input: () -> I, encode: (I) -> T): State<T> {
    val lock = Any()
    var last: Pair<I, T>? = null
    return derivedStateOf {
        val source = input()
        synchronized(lock) {
            last?.takeIf { it.first == source }?.second ?: encode(source).also { last = source to it }
        }
    }
}

/** 当前分支的网页共用一份已完成消息快照。楼层号只对应可见路径，不包含其他分支或生成中的文本。 */
internal class TavernSession(
    val state: AppState,
    val chat: Conversation = state.current,
    val branch: Branch = chat.active,
    private val background: List<ChatMessage>? = null
) {
    fun observeEdits(invalidate: (Int, Int) -> Unit) = state.events.subscribe("host:inlineWebViews") {
        if (it.chatId == chat.id) invalidate(it.messageId, it.contentRevision)
    }

    val frames get() = state.tavern.frames
    val pageSizes get() = state.tavern.pageSizes
    val frontend = chat.tavernFrontend
    private val position = chat.historyPosition
    private val changes = branch.cardChanges.takeIf { background == null }
    val bridge = frontend != null && frontend.allows(FillDraft) && frontend.allows(WriteExtension)
    private val preset = chat.preset
    private val presetOwner = "preset:${preset.id}"
    // 两个来源共用酒馆的脚本 ID 空间。只为冲突的预设脚本分配会话内别名。
    private val presetAliases = buildMap {
        val used = chat.role.tavernScripts.mapTo(mutableSetOf()) { it.id }
        for (script in chat.presetHelper.scripts) {
            var id = script.id
            while (!used.add(id)) id = "preset:$id"
            if (id != script.id) put(script.id, id)
        }
    }
    private val originalIds = presetAliases.entries.associate { it.value to it.key }
    private fun TavernScript.owner() = if (preset) presetOwner else chat.role.id
    private fun TavernScript.sourceId() = originalIds[id] ?: id
    val scripts = if (!bridge) emptyList() else (chat.presetHelper.scripts + chat.role.tavernScripts)
        .filter { state.plugins.scriptEnabled(chat, it) }
        .map { script -> if (script.preset) presetAliases[script.id]?.let { script.copy(id = it) } ?: script else script }
        .let { enabled ->
            // 需要共享可调用对象的脚本必须使用同一 window，不能经 JSON 转发函数。
            if (!supportsWebPanels || enabled.none { it.browser || "initializeGlobal" in it.code }) enabled else enabled.map {
                if (!it.browser && ("initializeGlobal" in it.code || "waitGlobalInitialized" in it.code))
                    it.copy(sharedBrowser = true) else it
            }
        }
    val scriptsAuthorized get() = scripts.isNotEmpty() &&
        active() && state.tavern.session === this
    var loadErrors by mutableStateOf(emptyList<String>())
    var runtimeError by mutableStateOf<String?>(null)
        private set
    var eventError by mutableStateOf<String?>(null)
    var displayStyle by mutableStateOf("")
        private set
    val display by lazy {
        MessageDisplay(chat, state.renderCache, loading = { loading }, scriptProfile = { scriptProfile }) {
            mirrorMessages && scriptsAuthorized && WebDependency.Helper in state.webPreferences.dependencies
        }
    }
    val webErrors = mutableStateMapOf<String, String>()

    fun reportScriptError(line: String, page: String? = null) {
        val reason = when {
            line.startsWith("lumina:event-error:") -> line.removePrefix("lumina:event-error:").lineSequence().first()
            page == null -> return
            line.startsWith("Uncaught SyntaxError") -> "网页脚本解析失败。请检查角色卡脚本，或尝试更新 Android System WebView。"
            line.startsWith("Uncaught ") -> "网页脚本运行出错，部分交互可能不可用。"
            else -> return
        }
        if (page == null) eventError = reason else webErrors[page] = reason
    }

    // 自定义解析器、Zod 和事件监听器可在脚本执行时动态注册。每次重放只选择一个引擎。
    private val engine = if (chat.mvuEnabled && scripts.none { !it.browser })
        MvuPlugin.engine(state.plugins.cache(MvuPlugin.id, chat.id)) else null
    private val writes get() = branch.variableWrites

    // 网页和自动脚本使用同一组逻辑名，宿主只允许访问当前角色、预设和已开启的脚本。
    private val keys = buildMap {
        if (!bridge) return@buildMap
        put("global", "global")
        put("character", "character:${chat.role.id}")
        put("preset", presetOwner)
        for (script in scripts) put("script:${script.id}", "script:${script.owner()}:${script.sourceId()}")
    }
    private val defaults = buildMap {
        if (!bridge) return@buildMap
        chat.presetHelper.variables?.takeIf { it.isNotEmpty() }?.let { put("preset", it) }
        chat.role.tavernHelper.variables?.takeIf { it.isNotEmpty() }?.let { put("character", it) }
        for (script in scripts) script.data?.takeIf { it.isNotEmpty() }?.let { put("script:${script.id}", it) }
    }

    private fun uses(pattern: Regex) = scripts.any { pattern.containsMatchIn(it.code) } ||
        chat.scripts.any { pattern.containsMatchIn(it.replace) }
    val panelNode = frontend?.let { plugin ->
        plugin.browserNode?.takeIf {
            scripts.any { script -> script.browser && (plugin.watch.isEmpty() || plugin.watch.any { it in script.code }) }
        }
    }
    val mirrorMessages get() = panelNode != null
    private val scriptProfile by lazy {
        if (panelNode == null) null else signature(chat.role.id, buildJsonArray {
            add(preset.id)
            add(panelNode.id)
            add(panelNode.version)
            for (script in scripts) {
                add(script.owner())
                add(script.id)
                add(script.code)
                add(script.data ?: JsonNull)
            }
        })
    }
    private val includePreset = bridge && uses(presetAccess)
    private val includeProfile = bridge && (uses(profileAccess) || scripts.any { it.browser })
    private val includeBooks = bridge && uses(bookAccess)
    private val includeSwipes = bridge && uses(swipeAccess)
    private fun List<ChatMessage>.usesInline(pattern: Regex) = bridge && any {
        it.text.contains("<script", true) && pattern.containsMatchIn(it.text)
    }

    private fun currentPath() = state.chats.firstOrNull() === chat && chat.active === branch &&
        position == chat.historyPosition && chat.preset.id == preset.id && chat.tavernFrontend === frontend

    private fun attached() = bridge && currentPath()

    fun active() = state.plugins.tavernHelper && attached()

    private val profilePersona by derivedStateOf(structuralEqualityPolicy()) {
        chat.library.persona(chat, background ?: chat.storyPath, branch)
    }
    val userName get() = chat.library.name(profilePersona) ?: "用户"
    private val profile by cachedStateOf({ chat.tavernProfile(profilePersona, scripts) }) { it.toJson(presetAliases) }
    private val presetData by derivedStateOf { chat.tavernPresetData() }
    private val bookUses by derivedStateOf { chat.library.bookUses(chat, profilePersona).filterNot { it.disabled } }
    private val bookEntries by cachedStateOf({ bookUses.mapNotNull { chat.library.worldBooks[it.id] } }) { books ->
        books.associate { it.id to it.tavernEntries() }
    }

    private fun scriptButtons(script: TavernScript) = if (script.buttonsHidden) null
        else state.tavern.scopes["buttons:${script.owner()}"]?.get(script.sourceId()) as? JsonArray ?: script.buttons

    // 在同一个 Compose 快照中采集原文和显示规则。挂起的正则任务只消费这份输入。
    inner class Draft(private val raw: JsonObject, private val display: Map<Int, DisplayInput>, val needsWorker: Boolean) {
        private val lock = Mutex()
        private var resolved: JsonObject? = null
        val books get() = raw["books"]?.jsonArray

        suspend fun resolve(): JsonObject {
            if (display.isEmpty()) return raw
            return lock.withLock {
                resolved?.let { return it }
                val rows = raw.getValue("messages").jsonArray.toMutableList()
                for ((index, input) in display) {
                    val text = state.renderCache.render(input)
                    val row = rows[index].jsonObject
                    if (text != row.getValue("text").jsonPrimitive.content) {
                        rows[index] = JsonObject(row + ("display" to JsonPrimitive(text)))
                    }
                }
                JsonObject(raw + ("messages" to JsonArray(rows))).also { resolved = it }
            }
        }
    }

    val draft get() = readChatSnapshot { draftState.value }
    private val draftState = derivedStateOf {
        if (background == null && (!currentPath() || engine == null && !bridge)) return@derivedStateOf null
        val path = background ?: chat.storyPath
        val story = if (background != null) TavernReplay(path, branch.id, null) else chat.storyReplay ?: return@derivedStateOf null
        val library = chat.library
        val persona = profilePersona
        val user = userName
        val books = bookUses
        fun book(id: String) = library.worldBooks[id]?.withTavernEntries(story.books[id])
        val mirrors = mutableMapOf<Int, DisplayInput>()
        val raw = buildJsonObject {
            put("hostApi", TavernCompatibility.hostApi)
            put("chatId", "${chat.id}:${branch.id}")
            put("user", user)
            put("character", chat.role.title)
            put("avatar", "${chat.role.id}.png")
            put("personaId", persona)
            put("preset", chat.preset.title)
            put("metadata", story.metadata)
            chat.memory.chatModel?.let {
                put("model", it.modelId)
                put("capacity", it.capacity)
                put("maxOutput", it.maxOutput)
            }
            val needsPreset = includePreset || path.usesInline(presetAccess)
            if (needsPreset) put("presetData", presetData)
            val needsProfile = needsPreset || includeProfile || path.usesInline(profileAccess)
            if (needsProfile) {
                put("profile", profile)
            }
            changes?.let { put("changes", it) }
            putJsonArray("hiddenButtons") { for (script in scripts) if (script.buttonsHidden) add(script.id) }
            putJsonObject("buttons") { for (script in scripts) scriptButtons(script)?.let { put(script.id, it) } }
            put("variables", story.variables)
            if (branch.opening in chat.role.openingIds && (includeSwipes || path.usesInline(swipeAccess))) {
                put("swipe", chat.role.openingIds.indexOf(branch.opening))
                putJsonArray("swipes") {
                    for (i in chat.role.openings.indices) add(chat.role.greeting(i, user))
                }
            }
            val fullBooks = includeBooks || path.usesInline(bookAccess)
            if (fullBooks || needsProfile) putJsonArray("books") {
                for (use in books) {
                    val book = library.worldBooks[use.id] ?: continue
                    addJsonObject {
                        put("id", book.id)
                        put("name", book.title)
                        putJsonArray("sources") { for (source in use.sources) add(source.name) }
                        if (fullBooks) put("entries", story.books[book.id] ?: bookEntries.getValue(book.id))
                    }
                }
            }
            putJsonObject("scopes") {
                for ((name, key) in keys) (state.tavern.scopes[key] ?: defaults[name])?.let { put(name, it) }
            }
            // [initvar] 通常关闭提示词注入，仍作为角色卡的初始数据使用。
            val primary = books.firstOrNull { BookSource.Character in it.sources }?.id
            val initial = books.filter { BookSource.Global in it.sources || BookSource.Character in it.sources }
                .mapNotNull { book(it.id) }
                .map { book -> book to book.entries.filter { it.title.contains("[initvar]", ignoreCase = true) } }
                .filter { it.second.isNotEmpty() }
            putJsonArray("initvarBooks") { for ((book, _) in initial) add(book.title) }
            putJsonArray("initvars") { for ((_, entries) in initial) for (entry in entries) add(entry.text) }
            putJsonArray("initvarIds") {
                initial.forEachIndexed { index, (book, entries) ->
                    repeat(entries.size) { add(if (book.id == primary) 0 else index + 1) }
                }
            }
            putJsonArray("messages") {
                for ((index, message) in path.withIndex()) addJsonObject {
                    put("id", message.id)
                    if (mirrorMessages && !message.fromUser) {
                        val input = chat.displayInput(message, path.lastIndex - index)
                        if (input.rules.isNotEmpty()) mirrors[index] = input
                        else if (input.text != message.text) put("display", input.text)
                    }
                    put("key", message.variableKey)
                    if (message.extension(TavernStopped) != null || message.extension(StoppedReply) != null) put("stopped", true)
                    put("name", if (message.fromUser) library.name(message.senderId) ?: user else chat.role.title)
                    put("user", message.fromUser)
                    put("text", message.text)
                    message.sentAt?.let { put("sentAt", it) }
                    message.tavernMetadata?.let { metadata ->
                        metadata.forEach { (key, value) -> put(key, value) }
                        put("origin", "extension")
                    }
                    story.update(message)?.let { put("update", it) }
                    put("data", story.data(message))
                }
            }
        }
        val worker = engine == null && frontend != null && (
            scripts.any { !it.browser } || raw.getValue("initvars").jsonArray.isNotEmpty() ||
                raw.getValue("messages").jsonArray.any { "update" in it.jsonObject } ||
                path.any { !it.fromUser && (MvuSyntax.hasUpdates(it.text) || it.text.contains("<initvar", true)) }
            )
        Draft(raw, mirrors, worker)
    }

    suspend fun prepareHistory() {
        if (background != null) withContext(Dispatchers.Default) { preloadTavernHistory(background) }
        else if (currentPath()) chat.prepareTavernHistory()
    }

    suspend fun prepareInput() = withContext(Dispatchers.Default) {
        prepareHistory()
        draft?.resolve()
    }
    suspend fun needsWorker() = withContext(Dispatchers.Default) { draft?.needsWorker == true }

    suspend fun variableFrames(data: JsonObject): JsonObject {
        val native = engine ?: return JsonObject(emptyMap())
        val messages = data.getValue("messages").jsonArray.map { item ->
            val row = item.jsonObject
            VariableMessage(
                row.getValue("id").jsonPrimitive.int, row.getValue("key").jsonPrimitive.content.substringAfter(':').toInt(),
                (row["update"] ?: row.getValue("text")).jsonPrimitive.content, row.getValue("user").jsonPrimitive.boolean,
                row["stopped"]?.jsonPrimitive?.boolean == true, row.getValue("data").jsonObject["stat_data"] as? JsonObject,
                strict = row["strict"] == JsonPrimitive(true), trialBase = row["trialBase"] as? JsonObject
            )
        }
        val variables = data.getValue("variables").jsonObject
        val scopes = data.getValue("scopes").jsonObject
        val user = data.getValue("user").jsonPrimitive.content
        val character = data.getValue("character").jsonPrimitive.content
        val initial = data.getValue("initvars").jsonArray.map { it.jsonPrimitive.content }
        val ids = data.getValue("initvarIds").jsonArray.map { it.jsonPrimitive.int }
        val frames = native.replay(VariableInput(initial, user, character, messages, ids, variables) { block, stat ->
            if ("{{" !in block && '<' !in block) return@VariableInput block
            val text = expandTavernVariables(block) { type ->
                when (type) {
                    "message" -> buildJsonObject { stat?.let { put("stat_data", it) } }
                    "chat" -> variables
                    else -> scopes[type]?.jsonObject ?: JsonObject(emptyMap())
                }
            }
            macro.replace(text) { match ->
                val (token, key, name) = match.destructured
                when (token.ifEmpty { name }.lowercase()) {
                    "user" -> user
                    "char" -> character
                    "messageid", "lastmessageid" -> messages.lastIndex.toString()
                    "lastmessage" -> messages.lastOrNull()?.text.orEmpty()
                    "lastusermessage" -> messages.lastOrNull { it.fromUser }?.text.orEmpty()
                    "lastcharmessage" -> messages.lastOrNull { !it.fromUser }?.text.orEmpty()
                    else -> variables[key.trim()]?.let { if (it is JsonPrimitive) it.contentOrNull.orEmpty() else it.toString() }.orEmpty()
                }
            }
        })
        return buildJsonObject {
            frames.initial?.let { put("initial", it) }
            messages.forEachIndexed { i, message -> frames.changes[message.id]?.let { put(i.toString(), it) } }
            if (frames.applied.isNotEmpty()) putJsonObject("applied") {
                messages.forEachIndexed { i, message ->
                    frames.applied[message.id]?.let { put(i.toString(), JsonArray(it.map(::JsonPrimitive))) }
                }
            }
        }
    }

    val waitForBrowserHook get() = supportsWebPanels &&
        WebDependency.Helper in state.webPreferences.dependencies &&
        scripts.any { it.browser && requestHook.containsMatchIn(it.code) }
    var browserRequest by mutableStateOf<(suspend (JsonObject) -> JsonArray)?>(null)
    val buttons by derivedStateOf {
        buildMap {
            for (script in scripts) scriptButtons(script)?.let { put(script.id, it.visibleNames()) }
        }
    }

    private fun JsonArray.visibleNames() = mapNotNull {
        val button = it.jsonObject
        if (button["visible"] == JsonPrimitive(false)) null else button["name"]?.jsonPrimitive?.content
    }.distinct()

    fun click(script: String, name: String) {
        state.panel = null
        state.viewModelScope.launch {
            try {
                if (scripts.any { it.id == script && it.browser } && scriptsAuthorized) {
                    branch.tavernEvent("script_button_$script:$name")
                } else state.tavern.click(this@TavernSession, script, name)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                eventError = "$name · 脚本按钮执行失败"
                chat.notice = "脚本按钮执行失败"
            }
        }
    }

    var showVariables by mutableStateOf(false)
    var panelFullscreen by mutableStateOf(false)
    private val inlineStart = CompletableDeferred<Unit>()

    // 角色脚本可能没有成功挂载，超时后本会话的网页都直接放行。
    suspend fun awaitScriptFrame() {
        if (inlineStart.isCompleted) return
        withTimeoutOrNull(300L) { inlineStart.await() } ?: allowInlinePages()
    }

    // 整个会话共用一次首屏等待窗口，翻阅历史和重新打开网页不再重复等待。
    private var panelStart: TimeSource.Monotonic.ValueTimeMark? = null
    private var panelFailed by mutableStateOf(false)

    fun allowInlinePages(failed: Boolean = false) {
        if (failed) panelFailed = true
        if (panelStart == null) panelStart = TimeSource.Monotonic.markNow()
        inlineStart.complete(Unit)
    }

    fun waitingForPanel() = mirrorMessages && !panelFailed && scriptsAuthorized &&
        (panelStart?.elapsedNow()?.inWholeMilliseconds ?: 0L) < PanelWaitMillis

    fun canRestorePanel(message: ChatMessage) =
        mirrorMessages && !panelFailed && scriptsAuthorized && !display.hasDisplay(message)

    suspend fun awaitInitialPanel(message: ChatMessage, index: Int) {
        if (!waitingForPanel()) return
        val start = panelStart ?: TimeSource.Monotonic.markNow().also { panelStart = it }
        withTimeoutOrNull(PanelWaitMillis - start.elapsedNow().inWholeMilliseconds) {
            snapshotFlow {
                panelFailed || !scriptsAuthorized || display.panel(message, index) != null || display.replacement(message) != null
            }.first { it }
        }
    }

    val loading by derivedStateOf(structuralEqualityPolicy()) { active() && prepared == null && runtimeError == null }

    private var revision by mutableIntStateOf(0)
    private var prepared by mutableStateOf<PageState?>(null)
    val input get() = if (currentPath()) prepared?.input else null

    class PageState(val input: JsonObject, val page: JsonObject?)
    class Publication(val frames: TavernFrames, val replay: TavernReplay?, val web: PageState)

    suspend fun preparePublication(data: JsonObject, changes: JsonObject) = withContext(Dispatchers.Default) {
        val initial = changes["initial"]?.jsonObject
        var stat = initial
        val stats = buildMap {
            if (changes.isEmpty()) return@buildMap
            for ((i, message) in data.getValue("messages").jsonArray.withIndex()) {
                stat = changes[i.toString()]?.jsonObject ?: stat
                stat?.let { put(message.jsonObject.getValue("key").jsonPrimitive.content, it) }
            }
        }
        val applied = changes["applied"]?.jsonObject.orEmpty().entries.associate { (index, blocks) ->
            val message = data.getValue("messages").jsonArray[index.toInt()].jsonObject
            message.getValue("key").jsonPrimitive.content to blocks.jsonArray.map { it.jsonPrimitive.content }
        }
        val details = changes["details"]?.jsonObject.orEmpty().entries.associate { (index, extra) ->
            data.getValue("messages").jsonArray[index.toInt()].jsonObject.getValue("key").jsonPrimitive.content to extra.jsonObject
        }
        val next = TavernFrames(initial, stats, data.getValue("scopes").jsonObject, applied, details)
        val frames = branch.tavernFrames.takeIf { it == next } ?: next
        // 全局变量参与历史正文展开。楼层状态、脚本作用域等更新只需替换各自的快照。
        val replay = readChatSnapshot {
            if (background == null && frames.global != branch.tavernGlobals && currentPath() && chat.storyReady)
                TavernReplay(chat.storyPath, branch.id, frames.global) else null
        }
        fun publication(page: JsonObject?): Publication {
            val web = prepared?.takeIf { it.input == data && it.page == page } ?: PageState(data, page)
            return Publication(frames, replay, web)
        }
        if (background != null || !bridge) return@withContext publication(null)
        val rows = data.getValue("messages").jsonArray
        val messages = if (stats.isEmpty()) rows else JsonArray(rows.map { item ->
            val row = item.jsonObject
            val key = row.getValue("key").jsonPrimitive.content
            val stat = frames.stats[key] ?: return@map row
            val vars = JsonObject(row.getValue("data").jsonObject + frames.details[key].orEmpty() + ("stat_data" to stat))
            JsonObject(row + ("data" to vars))
        })
        publication(buildJsonObject {
            data.forEach { (key, value) -> put(key, value) }
            put("prepared", true)
            put("relay", true)
            initial?.let { put("initial", it) }
            put("messages", messages)
        })
    }

    fun publish(result: Publication) {
        branch.tavernFrames = result.frames
        result.replay?.let(chat::publishReplay)
        prepared = result.web
        runtimeError = null
    }

    // 脚本启动失败时，网页仍可使用已完成正则处理的输入，不覆盖上次成功的变量结果。
    fun publishFailure(data: JsonObject, reason: String) {
        if (bridge && prepared?.page == null) prepared = PageState(data, null)
        runtimeError = reason
    }

    // 分析状态和校验版本单独更新，复用已经合并变量的消息列表。
    val snapshot by derivedStateOf {
        if (!active()) return@derivedStateOf null
        val result = prepared ?: return@derivedStateOf null
        val data = result.page ?: return@derivedStateOf TavernSnapshot(result.input)
        TavernSnapshot(data, branch.analysis != null, revision)
    }

    fun relay(payload: String) {
        if (!active()) return
        val event = runCatching { Json.parseToJsonElement(payload).jsonArray }.getOrNull() ?: return
        if (event.firstOrNull() != JsonPrimitive("__lwRelay")) return
        val name = (event.getOrNull(2) as? JsonPrimitive)?.contentOrNull ?: return
        if (name != "__lwDisplayClick" && !name.startsWith("script_button_")) branch.tavernEvents.tryEmit(event)
    }

    // 一次点击的变更记在可见路径末端，回看更早的节点时不会提前生效。
    suspend fun apply(source: ChatMessage?, payload: String): Boolean {
        if (!active()) return false
        val action = Json.parseToJsonElement(payload).jsonObject
        val messages = action["messages"]?.jsonObject
        val edits = action["send"] as? JsonArray
        val validation = buildJsonObject {
            messages?.forEach { (key, data) -> put(key, data) }
            edits?.forEachIndexed { i, op ->
                op.jsonObject.getValue("rows").jsonArray.forEachIndexed { j, row ->
                    row.jsonObject["data"]?.let { put("row:$i:$j", it.jsonObject) }
                }
            }
        }
        if (validation.isNotEmpty() && needsWorker() && !state.tavern.validate(this, validation)) {
            revision++
            if (active()) chat.notice = "网页变量校验失败，已保留原值"
            return false
        }
        return write(source, action, interactive = source != null || scriptsAuthorized)
    }

    fun updateDisplay(values: JsonObject) {
        if (!scriptsAuthorized || panelNode == null) return
        for ((key, value) in values) {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            display.replace(key, text, (value as? JsonArray)?.map { it.jsonPrimitive.contentOrNull })
        }
    }

    suspend fun write(source: ChatMessage?, action: JsonObject, interactive: Boolean = false): Boolean = writes.withLock {
        var sourceRevision = source?.contentRevision
        fun current() = attached() && if (source == null) state.tavern.session === this
            else active() && state.tab == Tab.Chat && state.panel == null && !chat.busy &&
                chat.storyPath.any { it.id == source.id && it.contentRevision == sourceRevision && !it.fromUser }
        if (!current()) return false
        action["displayClick"]?.jsonPrimitive?.intOrNull?.let { index ->
            if (source != null && interactive && scriptsAuthorized && display.hasDisplay(source)) {
                val fields = action["displayFields"] as? JsonObject ?: JsonNull
                branch.tavernEvent("__lwDisplayClick", JsonPrimitive(source.variableKey), JsonPrimitive(index), fields)
            }
            return false
        }
        if (("display" in action || "displayStyle" in action) &&
            (panelNode == null || action["renderNode"]?.jsonPrimitive?.content != panelNode.id)) return false
        action["displayStyle"]?.jsonPrimitive?.contentOrNull?.let { css ->
            if (source != null || !scriptsAuthorized) return false
            displayStyle = css
        }
        action["display"]?.jsonObject?.let { values ->
            if (source != null || !scriptsAuthorized) return false
            updateDisplay(values)
        }
        if (action.keys.all { it == "display" || it == "displayStyle" || it == "renderNode" }) return false
        val trees = action["scriptTrees"] as? JsonArray
        val presetTrees = action["presetScriptTrees"] as? JsonArray
        if (trees != null && scripts.none { !it.preset }) return false
        if (presetTrees != null && scripts.none { it.preset }) return false
        val regexes = action["characterRegexes"] as? JsonArray
        if ((trees != null || presetTrees != null || regexes != null) && (source != null || !scriptsAuthorized)) return false
        val buttonChanges = action["buttons"]?.jsonObject?.takeIf { source == null }.orEmpty()
        val edits = action["send"] as? JsonArray
        val text = (action["send"] as? JsonPrimitive)?.content?.trim()
        val trigger = action["trigger"] == JsonPrimitive(true)
        val sending = text != null || edits != null || trigger
        if (sending && branch.analysis != null) {
            chat.notice = "请等待变量解析完成或停止解析"
            return false
        }
        if (sending && (!interactive || !active() || frontend?.allows(TavernSend) != true ||
                state.tab != Tab.Chat || state.panel != null || chat.busy || text?.isEmpty() == true)) return false
        val path = chat.storyPath
        if (edits != null && (edits.isEmpty() || path.size != chat.messages.size)) return false
        action["opening"]?.jsonPrimitive?.intOrNull?.let { index ->
            if (source == null || path.firstOrNull()?.parentId != 0) return false
            val opening = chat.role.openingIds.getOrNull(index) ?: return false
            chat.selectOpening(opening)
            return true
        }
        val owner = tavernPageOwner(branch.id)
        val draft = action["draft"]?.jsonPrimitive?.content?.takeIf {
            interactive && it.isNotBlank() && !chat.busy
        }
        // 世界书不依赖消息正则。后台查找结束后，确认操作仍属于当前会话。
        suspend fun bookId(name: String): String? {
            val id = withContext(Dispatchers.Default) {
                this@TavernSession.draft?.books?.firstOrNull { it.jsonObject["name"] == JsonPrimitive(name) }
                    ?.jsonObject?.get("id")?.jsonPrimitive?.content
            }
            return id?.takeIf { current() && active() }
        }
        action["chatBook"]?.jsonObject?.let { binding ->
            if (source != null || !scriptsAuthorized) return false
            val name = binding.getValue("name").jsonPrimitive.contentOrNull
            val linked = when {
                name == null -> null
                binding["create"] == JsonPrimitive(true) -> {
                    val book = WorldBook(Uuid.random().toString(), name)
                    if (!state.saveBook(book) || !scriptsAuthorized) return false
                    book.id
                }
                else -> bookId(name) ?: return false
            }
            val selection = chat.library.chatBooks[chat.id] ?: ChatBooks()
            val previous = chat.library.bookUses(chat).firstOrNull { !it.disabled && BookSource.Chat in it.sources }
            val remaining = selection.linked.filterNot { it == previous?.id || it == linked }
            state.updateChatBooks(selection.copy(linked = listOfNotNull(linked) + remaining))
        }
        val books = action["books"]?.jsonObject.orEmpty().entries.associate { (name, entries) ->
            val id = bookId(name) ?: return false
            val book = chat.library.worldBooks[id] ?: return false
            book.withTavernEntries(entries.jsonArray)
            id to entries
        }
        val changes = action["chat"]?.jsonObject.orEmpty()
        val edited = edits?.let { path.applyTavernEdits(it, branch.opening >= 0) }
        val shared = edited?.shared ?: path.size
        val rows = when {
            edited != null -> edited.rows.takeUnless { shared == path.size && shared == it.size }
            text != null -> listOf(TavernRow(null, buildJsonObject { put("role", "user"); put("text", text) }))
            else -> null
        }
        val variables = buildJsonObject {
            if (edited != null) {
                for (i in 0 until shared) {
                    edited.rows[i].patch["data"]?.let { put(i.toString(), it.jsonObject) }
                }
            }
            // 后续楼层可能保存了对前一楼层的修改。旋转后按原消息取最终值，再绑定到新分支。
            if (rows != null && edits?.any { "middle" in it.jsonObject } == true) {
                val story = requireNotNull(chat.storyReplay)
                for ((index, row) in rows.withIndex()) {
                    val original = row.original ?: continue
                    if (path.getOrNull(index) === original || "data" in row.patch) continue
                    val data = story.data(original).jsonObject
                    if (data.isNotEmpty() || original.extension(owner) != null) put(index.toString(), data)
                }
            }
            action["messages"]?.jsonObject?.forEach { (index, value) -> put(index, value) }
        }
        val metadata = action["metadata"] as? JsonObject
        val hasPatch = metadata != null || changes.isNotEmpty() || variables.isNotEmpty() || books.isNotEmpty()
        fun patch(result: List<ChatMessage>, key: String): MessageExtension? {
            if (!hasPatch) return null
            val tip = result.last()
            val previous = tip.jsonExtension(key)
            val messages = variables.entries.associate { (index, value) ->
                result[index.toInt()].tavernDataKey to value.jsonObject
            }
            val data = buildJsonObject {
                previous?.forEach { (field, value) -> put(field, value) }
                if (metadata != null) put("metadata", metadata)
                if (books.isNotEmpty()) put("books", JsonObject(previous?.get("books")?.jsonObject.orEmpty() + books))
                if (changes.isNotEmpty()) put("chat", JsonObject(previous?.get("chat")?.jsonObject.orEmpty() + changes))
                if (messages.isNotEmpty()) put("messages", JsonObject(previous?.get("messages")?.jsonObject.orEmpty() + messages))
            }
            return MessageExtension(tip.contentRevision, data.toString())
        }
        val size = if (text != null) path.size + 1 else rows?.size ?: path.size
        if (hasPatch && (size == 0 || variables.keys.any { it.toInt() !in 0 until size })) return false
        val scopes = action["scopes"]?.jsonObject.orEmpty().entries.associate { (name, value) ->
            keys.getValue(name) to value.jsonObject
        }
        val updates = scopes.toMutableMap()
        for ((id, buttons) in buttonChanges) {
            val script = scripts.find { it.id == id && !it.buttonsHidden } ?: continue
            val key = "buttons:${script.owner()}"
            val previous = updates[key] ?: state.tavern.scopes[key] ?: JsonObject(emptyMap())
            if (previous[script.sourceId()] != buttons) updates[key] = JsonObject(previous + (script.sourceId() to buttons))
        }
        if (updates.isNotEmpty() && !state.tavern.save(updates)) return false
        if (!current() || chat.storyPath != path) return false
        if (rows != null) {
            val prefix = if (hasPatch) minOf(shared, size - 1) else shared
            if (!chat.saveCardRows(prefix, if (edits != null) rows.drop(prefix) else rows, ::patch)) return false
        } else {
            if (edited?.opening != null) {
                val first = path.first()
                if (!chat.editCardOpening(edited.opening)) return false
                if (source?.id == first.id) sourceRevision = first.contentRevision + 1
                if (!current()) return false
            }
            if (hasPatch) {
                val result = chat.storyPath
                val data = requireNotNull(patch(result, owner))
                if (result.last().extension(owner) != data.payload && !chat.saveExtension(result.last().id, owner, data)) return false
                if (!current() || chat.storyPath.lastOrNull()?.id != path.last().id) return false
            }
        }
        if (presetTrees != null || trees != null) {
            if (!current()) return false
            val role = chat.role
            val settings = chat.library.settingsFor(preset)
            val next = presetTrees?.renameScripts(originalIds)
            if (next != null && next != settings.tavernHelper.trees) {
                val root = Json.parseToJsonElement(requireNotNull(settings.tavernSource)).jsonObject
                if (!state.savePresetEdit(preset, settings.copy(tavernSource = root.withTavernTrees(next).toString()))) return false
            }
            // 保存预设会重建脚本环境，同批角色目录仍由原角色和当前授权决定。
            if (trees != null) {
                if (!active() || chat.role !== role || !state.plugins.cardPermission(role.id)) return false
                if (!state.saveScriptTrees(role, trees)) return false
            }
        }
        if (regexes != null && active()) {
            val rules = regexes.scripts()
            if (rules != chat.role.scripts) state.updateScripts(rules, ScriptOwner(ScriptSource.Character, chat.role.id))
        }
        if (sending) {
            if (trigger) {
                if (!state.modelReady) chat.notice = "请先选择聊天模型"
                else chat.triggerFromCard(state.viewModelScope)
            }
            return true
        }
        if (draft == null) return false
        val existing = chat.draft
        chat.draft = if (existing.isEmpty() || existing.endsWith('\n')) existing + draft else "$existing\n$draft"
        true
    }
}
