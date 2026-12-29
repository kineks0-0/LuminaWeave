package io.github.kineks0_0.luminaweave.app.plugins.tavern

import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.app.plugins.render.WebFrames
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.plugin.saveTavernScopes
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.readChatSnapshot
import io.github.kineks0_0.luminaweave.domain.chat.restrictsPrompts
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.GlobalResults
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.fromModelMessages
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 会话脚本的生命周期跟随角色和分支。翻页、滚动和 WebView 回收都不重新启动脚本。 */
internal class TavernRuntime(private val state: AppState, private val store: ChatStore?, val client: ChatClient) {
    val frames = WebFrames(state, store)
    val pageSizes = TavernPageSizes(state.events, state.renderStore)
    val scopes = mutableStateMapOf<String, JsonObject>()

    suspend fun save(changes: Map<String, JsonObject>): Boolean {
        if (store?.saveTavernScopes(changes) == false) return false
        scopes.putAll(changes)
        return true
    }

    // 首次发送将草稿会话改为已保存，仍沿用同一个脚本环境。
    private val currentChat by derivedStateOf(referentialEqualityPolicy()) { state.currentOrNull }
    val session by derivedStateOf {
        val chat = currentChat ?: return@derivedStateOf null
        if (chat.tavernFrontend == null && !chat.mvuEnabled) return@derivedStateOf null
        TavernSession(state, chat)
    }
    private val lock = Mutex()
    private var requests: TavernRequests? = null
    private var worker: TavernWorker? = null
    private var owner: TavernSession? = null
    private var previous: JsonObject? = null
    val error get() = session?.runtimeError

    private var observing: Job? = null
    private var scriptEvents: Job? = null

    fun start(scope: CoroutineScope) {
        if (observing == null) observing = scope.launch { listen() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun listen() {
        try {
            // 会话由宿主线程选定。切换会话或修改正文时只取消预处理，脚本执行仍按顺序完成。
            snapshotFlow { session }.flatMapLatest { current ->
                current?.prepareHistory()
                snapshotFlow { current?.draft }
                    .mapLatest { it?.resolve() }
                    .flowOn(Dispatchers.Default)
            }.collect { refresh() }
        } finally {
            withContext(NonCancellable) { lock.withLock { dispose() } }
        }
    }

    private suspend fun dispatch(current: TavernSession, event: JsonArray) {
        if (current !== session) return
        val name = event.first().jsonPrimitive.content
        if (name != "stream_token_received") refresh()
        lock.withLock {
            val js = worker?.takeIf { current === owner && current === session } ?: return
            try {
                val actions = withContext(Dispatchers.Default) {
                    js.event(name, JsonArray(event.drop(1)))
                    js.drain()
                }
                applyActions(current, actions, interactive = false)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = "$name · 事件处理失败"
                current.eventError = reason
                PluginLog.write("酒馆脚本", reason, "ERROR")
            }
        }
    }

    suspend fun click(current: TavernSession, script: String, name: String) {
        val actions = lock.withLock {
            val js = worker?.takeIf { current === owner && current === session } ?: return
            if (name !in current.buttons[script].orEmpty() || !current.active()) return
            withContext(Dispatchers.Default) {
                js.drain()
                js.click("script_button_$script:$name")
                js.drain()
            }
        }
        applyActions(current, actions, interactive = true)
    }

    private suspend fun applyActions(current: TavernSession, actions: List<JsonObject>, interactive: Boolean) {
        for (action in actions) {
            if (current !== owner || current !== session) return
            val signal = action["signal"] as? JsonArray
            if (signal != null) {
                if (current.active() && signal.firstOrNull() == JsonPrimitive("__lwRelay")) current.branch.tavernEvents.tryEmit(signal)
                continue
            }
            val batch = action["requests"] as? JsonArray
            val allowed = interactive || current.scriptsAuthorized
            if (batch == null || action.size > 1) current.write(null, action, allowed)
            if (batch != null && current === owner) requests?.accept(batch, allowed)
        }
    }

    private suspend fun reply(current: TavernSession, message: JsonObject) {
        val actions = lock.withLock {
            val js = worker?.takeIf { current === owner && current === session && current.active() } ?: return
            withContext(Dispatchers.Default) {
                js.reply(message)
                js.drain()
            }
        }
        applyActions(current, actions, interactive = false)
    }

    suspend fun prepareRequest(chat: Conversation, branch: Branch, parts: List<PromptPart>): List<PromptPart> {
        val current = session?.takeIf { it.chat === chat && it.branch === branch && it.active() } ?: return parts
        if (current.scripts.isEmpty()) return parts
        // 脚本按末条消息定位本轮输入，插件回复格式在脚本处理后追加。
        val format = parts.lastOrNull()?.takeIf { it.purpose == PromptPurpose.Format }
        val sent = (if (format == null) parts else parts.dropLast(1)).modelMessages()
        val original = buildJsonArray {
            for ((index, part) in sent.withIndex()) addJsonObject {
                put("role", part.role)
                put("content", part.text)
                put("_lwOrigin", index)
            }
        }
        fun request(messages: JsonArray) = buildJsonObject {
            put("messages", messages)
            put("model", chat.memory.chatModel?.modelId.orEmpty())
            put("stream", true)
            put("char_name", chat.role.title)
            put("user_name", current.userName)
            chat.memory.chatModel?.let { put("max_tokens", it.maxOutput) }
        }
        val messages = lock.withLock {
            val js = worker?.takeIf { current === owner } ?: return@withLock original
            val (updated, actions) = withContext(Dispatchers.Default) {
                val input = readChatSnapshot { request(original) }
                js.prepareRequest(input) to js.drain()
            }
            applyActions(current, actions, interactive = false)
            updated
        }
        val final = if (current.waitForBrowserHook) {
            withTimeout(4000) {
                val prepare = snapshotFlow { current.browserRequest }.filterNotNull().first()
                prepare(request(messages))
            }
        } else messages
        if (original == final) return parts
        if (chat.restrictsPrompts || chat.storyPath.any { it.hiddenFromPrompt }) {
            PluginLog.write("酒馆脚本", "消息受提示词过滤，已保留宿主生成的对话历史", "WARN")
            return parts
        }
        // 兼容重新构造消息对象的脚本。整组重建时只在角色序列不变时按位置匹配。
        val rows = final.map { it.jsonObject }
        val origins = rows.map { it["_lwOrigin"]?.jsonPrimitive?.int }
        val reserved = origins.filterNotNull().toSet()
        val aligned = reserved.isEmpty() && rows.size == sent.size &&
            rows.indices.all { rows[it]["role"] == original[it].jsonObject["role"] }
        val used = mutableSetOf<Int>()
        return rows.mapIndexed { index, row ->
            val role = row.getValue("role").jsonPrimitive.content
            require(role in setOf("system", "user", "assistant"))
            val text = row.getValue("content").jsonPrimitive.contentOrNull.orEmpty()
            val source = origins[index] ?: if (aligned) index else sent.indices.firstOrNull {
                it !in reserved && it !in used && sent[it].role == role && sent[it].text == text
            } ?: index.takeIf {
                // 部分脚本仅用新对象给本轮正文加前后缀。只能认回已过滤且完整保留的本轮内容。
                val old = sent.getOrNull(it)
                it !in reserved && old?.purpose == PromptPurpose.Turn && old.role == role && old.text in text
            }
            val part = source?.takeIf { used.add(it) }?.let(sent::getOrNull)
            when {
                part == null -> PromptPart(role, text, "角色卡脚本")
                part.role == role && part.text == text -> part
                else -> part.copy(role = role, text = text, origins = emptyMap())
            }
        }.fromModelMessages() + listOfNotNull(format)
    }

    private suspend fun dispose() {
        scriptEvents?.cancel()
        scriptEvents = null
        requests?.close()
        requests = null
        val old = worker
        worker = null
        owner = null
        previous = null
        if (old != null) withContext(Dispatchers.Default + NonCancellable) { old.close() }
    }

    suspend fun sync(chat: Conversation, branch: Branch) {
        val current = session
        if (current?.chat === chat && current.branch === branch) {
            refresh()
            // 消息事件可能同时写入脚本变量，预算和发送都需要看到此次写入。
            if (error == null && withContext(Dispatchers.Default) {
                current.draft?.let { it.needsWorker && it.resolve() != previous } == true
            }) refresh()
            return
        }
        // 生成途中已切换会话。只还原发起分支的变量，不重新启动其他会话的交互脚本。
        val path = branch.messages.filterNot { it.interrupted }
        val detached = TavernSession(state, chat, branch, path)
        val data = detached.prepareInput() ?: return
        val result = detached.preparePublication(data, replay(detached, data))
        if (data == detached.prepareInput() && path == branch.messages && session?.branch !== branch) detached.publish(result)
    }

    suspend fun replay(detached: TavernSession, data: JsonObject) = withContext(Dispatchers.Default) {
        if (!detached.needsWorker()) return@withContext detached.variableFrames(data)
        val plugin = requireNotNull(state.plugins.tavernEngine)
        val engine = TavernWorker("酒馆变量 · 会话 ${detached.chat.id}")
        try {
            engine.start(plugin, detached.scripts.filterNot(TavernScript::browser), data.toString())
            engine.frames()
        } finally {
            engine.close()
        }
    }

    suspend fun validate(current: TavernSession, messages: JsonObject): Boolean {
        refresh()
        return lock.withLock {
            if (current !== session || owner !== current) return@withLock false
            val js = worker ?: return@withLock false
            withContext(Dispatchers.Default) { js.validate(messages) }
        }
    }

    suspend fun refresh() = lock.withLock {
        val current = session
        if (owner !== current) dispose()
        if (current == null) return@withLock
        // 全局增减与楼层执行结果一同保存，重放、预览和切换分支都不重复执行。
        val globals = withContext(Dispatchers.Default) {
            current.prepareHistory()
            readChatSnapshot {
                if (!current.active() || current.chat.story?.pendingGlobals.isNullOrEmpty()) return@readChatSnapshot emptyList()
                val frames = current.branch.tavernFrames
                val latest = frames.copy(scopes = buildJsonObject { scopes["global"]?.let { put("global", it) } })
                TavernStory(current.chat.storyPath, current.branch.id, latest).pendingGlobals
            }
        }
        if (current !== session) return@withLock
        for ((message, marker, next) in globals) {
            if (current !== session || !current.active() ||
                !current.chat.saveExtension(message.id, GlobalResults, marker, next.toString())) return@withLock
            scopes["global"] = next
        }
        val (data, needsWorker) = withContext(Dispatchers.Default) {
            val draft = current.draft ?: return@withContext null
            val data = draft.resolve()
            if (data == previous) null else data to draft.needsWorker
        } ?: return@withLock
        if (current !== session) return@withLock
        if (!needsWorker && worker != null) dispose()
        val scripts = current.scripts.filterNot(TavernScript::browser)
        val source = if (needsWorker) "酒馆脚本 · 会话 ${current.chat.id}" else "MVU 变量 · 会话 ${current.chat.id}"
        try {
            // 在脚本启动前订阅分支事件。加载期间的事件在本次刷新释放锁后按顺序分发。
            if (needsWorker && scriptEvents == null) {
                scriptEvents = state.viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    current.branch.scriptEvents.collect { event -> dispatch(current, event) }
                }
            }
            val (frames, actions) = withContext(Dispatchers.Default) {
                if (!needsWorker) return@withContext current.variableFrames(data) to emptyList<JsonObject>()
                val snapshot = data.toString()
                val js = worker
                if (js == null) {
                    val created = TavernWorker(source) { current.reportScriptError(it) }
                    worker = created
                    requests = TavernRequests(current, state.viewModelScope) { reply(current, it) }
                    created.start(requireNotNull(state.plugins.tavernEngine), scripts, snapshot, allowRequests = scripts.isNotEmpty())
                } else js.update(snapshot)
                val engine = requireNotNull(worker)
                engine.frames() to engine.drain()
            }
            owner = current
            val result = current.preparePublication(data, frames)
            if (withContext(Dispatchers.Default) { current.draft?.resolve() != data } || current !== session) return@withLock
            current.loadErrors = worker?.loadErrors.orEmpty()
            previous = data
            current.publish(result)
            current.branch.cardChanges = null
            applyActions(current, actions, interactive = false)
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            dispose()
            val reason = e.message?.lineSequence()?.firstOrNull() ?: "脚本执行失败"
            if (current === session) current.publishFailure(data, reason)
            PluginLog.write(source, reason, "ERROR")
        }
    }
}
