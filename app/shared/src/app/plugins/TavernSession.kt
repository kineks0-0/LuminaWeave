package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.chat.StoppedReply
import io.github.kineks0_0.luminaweave.domain.library.BookSource
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.sdk.VariableInput
import io.github.kineks0_0.luminaweave.sdk.VariableMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

private val bookAccess = Regex("worldbook|lorebook", RegexOption.IGNORE_CASE)
private val swipeAccess = Regex("include_swipes", RegexOption.IGNORE_CASE)
private val macro = Regex("""\{\{(user|char|lastMessageId|lastMessage|lastUserMessage|lastCharMessage|messageId|getvar::([^{}]+))\}\}|<(user|char)>""", RegexOption.IGNORE_CASE)

/** 当前分支的网页共用一份已完成消息快照。楼层号只对应可见路径，不包含其他分支或生成中的文本。 */
internal class TavernSession(
    private val state: AppState,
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
    private val bridge = frontend != null && frontend.allows(FillDraft) && frontend.allows(WriteExtension)
    val scripts = if (bridge) chat.role.tavernScripts.filter { state.plugins.scriptEnabled(chat, it) } else emptyList()
    // 自定义解析器、Zod 和事件监听器可在脚本执行时动态注册。每次重放只选择一个引擎。
    private val engine = if (state.plugins.mvuEnabled(chat) && scripts.none { !it.browser })
        MvuPlugin.engine(state.plugins.cache(MvuPlugin.id, chat.id)) else null
    private val writes = Mutex()

    // 网页和自动脚本使用同一组逻辑名，宿主只允许访问当前角色、预设和已开启的脚本。
    private val keys = buildMap {
        if (!bridge) return@buildMap
        put("global", "global")
        put("character", "character:${chat.role.id}")
        put("preset", "preset:${chat.preset.id}")
        for (script in scripts) put("script:${script.id}", "script:${chat.role.id}:${script.id}")
    }
    private val defaults = buildMap {
        if (!bridge) return@buildMap
        chat.role.tavernHelper.variables?.takeIf { it.isNotEmpty() }?.let { put("character", it) }
        for (script in scripts) script.data?.takeIf { it.isNotEmpty() }?.let { put("script:${script.id}", it) }
    }

    private fun uses(pattern: Regex) = scripts.any { pattern.containsMatchIn(it.code) } ||
        chat.scripts.any { pattern.containsMatchIn(it.replace) }
    private val includeBooks = bridge && uses(bookAccess)
    private val includeSwipes = bridge && uses(swipeAccess)

    private fun currentPath() = state.chats.firstOrNull() === chat && chat.active === branch &&
        position == chat.historyPosition && chat.tavernFrontend === frontend

    private fun attached() = bridge && currentPath()

    fun active() = state.plugins.tavernHelper && attached()

    val input by derivedStateOf {
        if (background == null && (!currentPath() || engine == null && !bridge)) return@derivedStateOf null
        val path = background ?: chat.storyPath
        val story = if (background != null) TavernStory(path, branch.id) else chat.story ?: return@derivedStateOf null
        val library = chat.library
        val persona = library.persona(chat, path, branch)
        val user = library.name(persona) ?: "用户"
        val books = library.bookUses(chat, persona).filterNot { it.disabled }
        buildJsonObject {
            put("chatId", "${chat.id}:${branch.id}")
            put("user", user)
            put("character", chat.role.title)
            put("variables", story.variables)
            if (includeSwipes && branch.opening in chat.role.openingIds) {
                put("swipe", chat.role.openingIds.indexOf(branch.opening))
                putJsonArray("swipes") {
                    for (i in chat.role.openings.indices) add(chat.role.greeting(i, user))
                }
            }
            if (includeBooks) putJsonArray("books") {
                for (use in books) {
                    val book = library.worldBooks[use.id] ?: continue
                    addJsonObject {
                        put("name", book.title)
                        putJsonArray("sources") { for (source in use.sources) add(source.name) }
                        putJsonArray("entries") {
                            for ((i, entry) in book.entries.withIndex()) addJsonObject {
                                put("uid", entry.rules.originalIndex ?: i)
                                put("name", entry.title)
                                put("content", entry.text)
                                put("enabled", entry.enabled && entry.unsupported == null)
                                putJsonObject("strategy") {
                                    put("type", if (entry.constant) "constant" else "selective")
                                    putJsonArray("keys") { for (key in entry.keys) add(key) }
                                }
                            }
                        }
                    }
                }
            }
            putJsonObject("scopes") {
                for ((name, key) in keys) (state.tavern.scopes[key] ?: defaults[name])?.let { put(name, it) }
            }
            // [initvar] 通常关闭提示词注入，仍作为角色卡的初始数据使用。
            val initial = books.filter { BookSource.Character in it.sources }.mapNotNull { library.worldBooks[it.id] }
                .associate { book -> book.title to book.entries.filter { it.title.contains("[initvar]", ignoreCase = true) } }
                .filterValues { it.isNotEmpty() }
            putJsonArray("initvarBooks") { for (name in initial.keys) add(name) }
            putJsonArray("initvars") { for (entries in initial.values) for (entry in entries) add(entry.text) }
            putJsonArray("messages") {
                for (message in path) addJsonObject {
                    put("id", message.id)
                    put("key", message.variableKey)
                    if (message.extension(TavernStopped) != null || message.extension(StoppedReply) != null) put("stopped", true)
                    put("name", if (message.fromUser) library.name(message.senderId) ?: user else chat.role.title)
                    put("user", message.fromUser)
                    put("text", message.text)
                    put("data", story.data(message))
                }
            }
        }
    }

    val needsWorker by derivedStateOf {
        if (engine != null || frontend == null) return@derivedStateOf false
        scripts.any { !it.browser } || input?.get("initvars")?.jsonArray?.isNotEmpty() == true ||
            (background ?: chat.storyPath).any {
                !it.fromUser && '<' in it.text &&
                    (it.text.contains("<UpdateVariable", true) || it.text.contains("<initvar", true))
            }
    }

    suspend fun variableFrames(data: JsonObject): JsonObject {
        val native = engine ?: return JsonObject(emptyMap())
        val messages = data.getValue("messages").jsonArray.map { item ->
            val row = item.jsonObject
            VariableMessage(
                row.getValue("id").jsonPrimitive.int, row.getValue("key").jsonPrimitive.content.substringAfter(':').toInt(),
                row.getValue("text").jsonPrimitive.content, row.getValue("user").jsonPrimitive.boolean,
                row["stopped"]?.jsonPrimitive?.boolean == true, row.getValue("data").jsonObject["stat_data"] as? JsonObject
            )
        }
        val variables = data.getValue("variables").jsonObject
        val scopes = data.getValue("scopes").jsonObject
        val user = data.getValue("user").jsonPrimitive.content
        val character = data.getValue("character").jsonPrimitive.content
        val initial = data.getValue("initvars").jsonArray.map { it.jsonPrimitive.content }
        val frames = native.replay(VariableInput(initial, user, character, messages) { block, stat ->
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

    var showVariables by mutableStateOf(false)
    var panelFullscreen by mutableStateOf(false)
    var scriptInteractive = false
    private val inlineStart = CompletableDeferred<Unit>()

    // 角色脚本可能没有成功挂载，超时后本会话的网页都直接放行。
    suspend fun awaitScriptFrame() {
        if (inlineStart.isCompleted) return
        withTimeoutOrNull(300L) { inlineStart.await() } ?: allowInlinePages()
    }

    fun allowInlinePages() {
        inlineStart.complete(Unit)
    }

    val loading get() = active() && (engine != null || needsWorker) && prepared == null && state.tavern.error == null

    private var revision by mutableIntStateOf(0)
    private var prepared by mutableStateOf<JsonObject?>(null)
    fun publish(data: JsonObject, changes: JsonObject) {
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
        branch.tavernFrames = TavernFrames(initial, stats, data.getValue("scopes").jsonObject, applied)
        prepared = data
    }

    val snapshot by derivedStateOf {
        if (!active()) return@derivedStateOf null
        val data = prepared ?: return@derivedStateOf input?.toString()
        val messages = data.getValue("messages").jsonArray.map { item ->
            val row = item.jsonObject
            val stat = branch.tavernFrames.stats[row.getValue("key").jsonPrimitive.content] ?: return@map row
            val vars = JsonObject(row.getValue("data").jsonObject + ("stat_data" to stat))
            JsonObject(row + ("data" to vars))
        }
        buildJsonObject {
            data.forEach { (key, value) -> put(key, value) }
            put("revision", revision)
            put("prepared", true)
            put("relay", true)
            branch.tavernFrames.initial?.let { put("initial", it) }
            put("messages", JsonArray(messages))
        }.toString()
    }

    fun relay(payload: String) {
        if (!active()) return
        val event = runCatching { Json.parseToJsonElement(payload).jsonArray }.getOrNull() ?: return
        if ((event.firstOrNull() as? JsonPrimitive)?.isString == true) branch.tavernEvents.tryEmit(event)
    }

    // 网页只能提交草稿和变量。一次点击的变更记在可见路径末端，回看更早的节点时不会提前生效。
    suspend fun apply(source: ChatMessage?, payload: String): Boolean {
        if (!active()) return false
        val action = Json.parseToJsonElement(payload).jsonObject
        val messages = action["messages"]?.jsonObject
        if (messages != null && needsWorker && !state.tavern.validate(this, messages)) {
            revision++
            if (active()) chat.notice = "网页变量校验失败，已保留原值"
            return false
        }
        return write(source, action, interactive = source != null || scriptInteractive)
    }

    suspend fun write(source: ChatMessage?, action: JsonObject, interactive: Boolean = false): Boolean = writes.withLock {
        fun current() = attached() && if (source == null) state.tavern.session === this
            else active() && state.tab == Tab.Chat && state.panel == null && !chat.busy &&
                chat.storyPath.any { it.id == source.id && it.contentRevision == source.contentRevision && !it.fromUser }
        if (!current()) return false
        val path = chat.storyPath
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
        if (draft != null && chat.draft.isNotEmpty()) {
            chat.notice = "请先处理当前草稿。"
            return false
        }
        val scopes = action["scopes"]?.jsonObject.orEmpty().entries.associate { (name, value) ->
            keys.getValue(name) to value.jsonObject
        }
        if (scopes.isNotEmpty() && !state.tavern.save(scopes)) return false
        if (!current()) return false
        val tip = path.lastOrNull() ?: return false
        val changes = action["chat"]?.jsonObject.orEmpty()
        val messages = action["messages"]?.jsonObject.orEmpty().entries.associate { (index, value) ->
            requireNotNull(path.getOrNull(index.toInt())).variableKey to value.jsonObject
        }
        if (changes.isNotEmpty() || messages.isNotEmpty()) {
            val previous = tip.extension(owner)?.let { Json.parseToJsonElement(it).jsonObject }
            val patch = buildJsonObject {
                put("chat", JsonObject(previous?.get("chat")?.jsonObject.orEmpty() + changes))
                put("messages", JsonObject(previous?.get("messages")?.jsonObject.orEmpty() + messages))
            }
            if (!chat.saveExtension(tip.id, owner, MessageExtension(tip.contentRevision, patch.toString()))) return false
        }
        if (draft == null || !current() || chat.draft.isNotEmpty() || chat.storyPath.last().id != tip.id) return false
        chat.draft = draft
        true
    }
}
