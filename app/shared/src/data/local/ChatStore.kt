package io.github.kineks0_0.luminaweave.data.local

import androidx.compose.runtime.*
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.kineks0_0.luminaweave.domain.update.UpdatePreferences
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.ConversationStore
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.EffortSupport
import io.github.kineks0_0.luminaweave.domain.llm.Thinking
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.WebFrameSize
import io.github.kineks0_0.luminaweave.domain.plugin.WebPreferences
import io.github.kineks0_0.luminaweave.domain.plugin.DefaultPageHeight
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.tavernPageOwner
import io.github.kineks0_0.luminaweave.domain.plugin.ViewChoice
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.platform.decodeServiceKey
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.regex.*
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryRules

internal class ChatStore(builder: RoomDatabase.Builder<ChatDatabase>) : ConversationStore {
    data class Saved(
        val chats: List<SavedChat>, val library: LibraryData, val showNav: Boolean, val developerMode: Boolean,
        val appearance: Int, val streamingAnimation: Int, val smoothStreaming: Boolean, val streamingFollow: Int,
        val uiScalePercent: Int, val followSystemFontScale: Boolean, val inlinePages: Boolean,
        val tavernEnabled: Boolean, val tavernHelper: Boolean, val restrictTavernNetwork: Boolean,
        val pageHeight: IntRange, val webPreferences: WebPreferences, val webFrames: Map<WebFrameKey, WebFrameSize>,
        val plugins: List<PluginPackage>,
        val pluginOverrides: Map<Pair<String, Int>, Boolean>,
        val views: Map<Int, ViewChoice>, val catalog: String?, val tavernScopes: Map<String, JsonObject>,
        val updates: UpdatePreferences
    )

    class SavedChat(
        val id: Int,
        val role: Role,
        val title: String,
        val time: String,
        val paths: List<Branch>,
        val selectedBranchId: Int,
        val node: Int,
        val lastRequest: RequestSnapshot?
    )

    private val writes = Channel<suspend ChatDatabase.() -> Unit>(Channel.UNLIMITED)
    val loaded = CompletableDeferred<Saved?>()
    var failed by mutableStateOf(false)
        private set

    // 草稿、发送和流式正文按操作顺序落盘，避免旧内容覆盖后续操作。
    private val writer = CoroutineScope(Dispatchers.IO).launch {
        try {
            val builtIns = readBuiltInPlugins()
            val db = builder.setDriver(ChatDriver())
                .addMigrations(*legacyMigrations())
                .build()
            try {
                val saved = db.transaction {
                    val version = legacyVersion()
                    if (version != null && version < 13) {
                        for (book in legacyBooks()) {
                            val original = readWorldBook(book.id, "", book.original)
                            writeEntries(book.id, original.upgradeEntries(readEntries(book.id), version))
                        }
                    }
                    val result = restore(version ?: 15, builtIns)
                    if (version != null) clearLegacyVersion()
                    result
                }
                loaded.complete(saved)
                for (write in writes) db.write()
            } finally {
                db.close()
            }
        } catch (e: Exception) {
            failed = true
            loaded.complete(null)
            writes.cancel()
            e.printStackTrace()
        }
    }

    fun close(): Job {
        writes.close()
        return writer
    }

    private suspend fun <T> ChatDatabase.transaction(block: suspend ChatDao.() -> T): T =
        useWriterConnection { connection -> connection.immediateTransaction { store().block() } }

    private fun write(block: suspend ChatDao.() -> Unit) {
        writes.trySend { store().block() }
    }

    private fun writeTransaction(block: suspend ChatDao.() -> Unit) {
        writes.trySend { transaction(block) }
    }

    private suspend fun ChatDao.restore(previousVersion: Int, builtIns: List<PluginPackage>): Saved {
        val library = readLibrary()
        val chats = mutableListOf<SavedChat>()
        for (row in chats()) {
            val id = row.id
            val role = library.role(row.role)
            val chat = SavedChat(
                id = id,
                role = role,
                title = row.title,
                time = row.time,
                paths = readBranches(id, role, library, previousVersion < 4),
                selectedBranchId = row.active,
                node = row.node,
                lastRequest = readLastRequest(id)
            )
            chats.add(chat)
        }
        val prefs = mutableMapOf<String, Int>()
        for (row in preferences()) prefs[row.name] = row.enabled
        library.bookBudget = prefs["bookBudget"] ?: 0
        library.recursionSteps = prefs["recursionSteps"] ?: 0
        library.globalScripts = readScripts("") ?: emptyList()
        library.retries = prefs["retries"] ?: 1
        library.tokenUnit = TokenUnit.entries[prefs["tokenUnit"] ?: 0]
        val updates = updates()?.let {
            UpdatePreferences(it.automatic, it.prereleases, it.checkedAt, it.ignored)
        } ?: UpdatePreferences()
        val catalog = catalog()
        library.scanDepth = prefs["scanDepth"] ?: if (previousVersion in 1..5) migrateScanDepth(library) else library.scanDepth
        val plugins = builtIns.toMutableList()
        for (row in plugins()) {
            val id = row.id
            val enabled = row.enabled
            val defaultEnabled = row.defaultEnabled == true
            val index = builtIns.indexOfFirst { it.id == id }
            if (index >= 0) {
                plugins[index] = builtIns[index].copy(enabled = enabled, defaultEnabled = defaultEnabled)
            } else if (row.manifest != null) {
                plugins.add(PluginPackage(row.manifest, row.script.orEmpty(), enabled, defaultEnabled))
            }
        }
        val overrides = mutableMapOf<Pair<String, Int>, Boolean>()
        for (row in pluginOverrides()) overrides[row.plugin to row.chat] = row.enabled
        val views = mutableMapOf<Int, ViewChoice>()
        for (row in pluginViews()) {
            val slot = ViewSlot.entries.firstOrNull { it.key == row.slot } ?: continue
            views[row.chat] = ViewChoice(row.plugin, slot)
        }
        val scopes = mutableMapOf<String, JsonObject>()
        for (row in scopes()) scopes[row.scope] = Json.parseToJsonElement(row.payload).jsonObject
        // 启动时只读尺寸，图片等进入视口再读。
        val frames = mutableMapOf<WebFrameKey, WebFrameSize>()
        val webPreferences = WebPreferences.read(prefs)
        if (webPreferences.preview.enabled) {
            for (row in frameSizes()) {
                val key = WebFrameKey(row.chat, row.branch, row.message, row.revision, row.page)
                frames[key] = WebFrameSize(row.width, row.height, row.replyHeight, row.layout, row.bytes)
            }
        }
        return Saved(chats, library, prefs["navigation"] != 0, prefs["developerMode"] == 1,
            prefs["appearance"] ?: 0, prefs["streamingAnimation"] ?: 0, prefs["smoothStreaming"] == 1, prefs["streamingFollow"] ?: -1,
            prefs["uiScalePercent"] ?: 100, prefs["followSystemFontScale"] != 0,
            prefs["inlinePages"] == 1, prefs["tavernEnabled"] == 1, prefs["tavernHelper"] != 0, prefs["restrictTavernNetwork"] == 1,
            (prefs["pageMinHeight"] ?: DefaultPageHeight.first)..(prefs["pageMaxHeight"] ?: DefaultPageHeight.last),
            webPreferences, frames, plugins, overrides, views, catalog, scopes, updates)
    }

    // 旧深度只计历史。默认预设关闭世界书时，优先从开启世界书的预设迁移。
    private suspend fun ChatDao.migrateScanDepth(library: LibraryData): Int {
        val default = library.preset(0)
        val preset = (listOf(default) + PromptPreset.builtIns).firstOrNull { library.settingsFor(it).worldBooks } ?: default
        val depth = (presetDepth(preset.id) ?: 5) + 1
        insertPreference(PreferenceRow("scanDepth", depth))
        return depth
    }

    private suspend fun ChatDao.readMessages(chatId: Int): MutableMap<Int, ChatMessage> {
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
                senderId = row.sender
            )
            messages[message.id] = message
        }
        return messages
    }

    /** 分支只保存末条消息的 ID。沿父节点回到起点，再反转为阅读顺序，共同历史只读一次。 */
    private suspend fun ChatDao.readBranches(chatId: Int, role: Role, library: LibraryData, legacy: Boolean): List<Branch> {
        val messages = readMessages(chatId)
        val branches = mutableListOf<Branch>()
        for (row in branches(chatId)) {
            val path = mutableListOf<ChatMessage>()
            var node = row.tip
            while (node != 0) {
                val message = messages.getValue(node)
                path.add(message)
                node = message.parentId
            }
            val id = row.id
            var opening = row.opening
            if (legacy) {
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
            branches.add(Branch(id, path.asReversed(), row.draft, row.waiting,
                row.visited, opening, row.position))
        }
        val byId = branches.associateBy { it.id }
        for (row in summaries(chatId)) byId.getValue(row.branch).summaries.add(MemorySummary(
            row.version, row.atCount, row.covered,
            row.baseVersion, row.body))
        return branches
    }

    private suspend fun ChatDao.readLastRequest(chatId: Int): RequestSnapshot? {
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

    private suspend fun ChatDao.readLibrary(): LibraryData {
        val data = LibraryData()
        for (row in libraryItems()) data.items.add(LibraryItem(row.id, Kind.valueOf(row.kind), row.title))
        if (data.items.isEmpty()) {
            data.seed()
            data.items.forEach { addItem(it) }
        } else {
            readCards(data)
            readProfiles(data)
            readBookEdits(data)
            readBookLinks(data)
            for (row in roleBooks()) data.books.add(data.role(row.role) to row.book)
            for (row in pinnedRoles()) data.pinned.add(data.role(row.role))
        }
        for (row in personas()) data.personas[PersonaUse(row.chat, row.branch, row.node)] = row.persona
        for (row in presets()) data.presetIds[row.chat] = row.preset
        for (row in settings()) {
            val id = row.preset
            if (PromptPreset.builtIns.none { preset -> preset.id == id }) data.presets.add(PromptPreset(id, row.title.orEmpty()))
            val books = row.books
            val limit = row.historyLimit
            data.settings[id] = if (row.blocks == null) {
                PromptSettings(row.character, row.persona, row.examples, books, limit)
            } else {
                readPromptSettings(row.blocks, limit, books, row.keepRecent, row.compression)
            }
        }
        for (row in models()) data.models[row.chat] = row.model
        for (row in services()) {
            val url = row.url
            data.services[row.id] = ChatService(row.id, row.name, url,
                decodeServiceKey(url, row.credential), row.requiresKey, protocol = ServiceProtocol.valueOf(row.protocol))
        }
        for (row in modelSettings()) {
            val service = row.service
            val model = row.model
            val preset = data.services[service]?.preset?.models?.find { entry -> entry.id == model }
            val thinking = if (row.levels == null) Thinking(preset?.effort) else {
                fun effort(level: String?) = level?.let(Effort::from)
                val levels = row.levels.split(',').mapNotNull(Effort::from)
                val detected = row.detected == true
                Thinking(if (detected) EffortSupport(levels, effort(row.defaultLevel)) else null,
                    if (detected) emptyList() else levels, effort(row.chat), effort(row.compression), effort(row.organization), effort(row.title) ?: Effort.None)
            }
            data.configs[row.id] = ChatModel(row.id, service, model, row.capacity, row.maxOutput, thinking,
                row.maxInput, row.outputLimit, row.estimated == true)
        }
        return data
    }

    private suspend fun ChatDao.readBookLinks(data: LibraryData) {
        for (row in globalBooks()) data.globalBooks.add(row.book)
        for (row in personaBooks()) {
            val id = row.persona
            data.personaBooks[id] = data.personaBooks[id].orEmpty() + row.book
        }
        for (row in chatBooks()) {
            val id = row.chat
            val book = row.book
            val use = data.chatBooks[id] ?: ChatBooks()
            data.chatBooks[id] = ChatBooks(
                if (row.linked) use.linked + book else use.linked,
                if (row.disabled) use.disabled + book else use.disabled
            )
        }
    }

    private suspend fun ChatDao.readScripts(owner: String) =
        scripts(owner)?.let { Json.parseToJsonElement(it).scripts() }

    fun saveScripts(owner: String, scripts: List<RegexScript>) =
        write { putRegexScript(RegexScriptRow(owner, scripts.scriptsJson().toString())) }

    private suspend fun ChatDao.readCards(data: LibraryData) {
        for (row in cards()) {
            val id = row.id
            if (id == Role.Assistant.id && row.bio == null) {
                val role = Role.Assistant
                data.roles.add(readScripts(id)?.let { role.copy(scripts = it) } ?: role)
                continue
            }
            val openings = Json.parseToJsonElement(row.openings.orEmpty()).jsonArray.map { it.jsonPrimitive.content }
            val ids = Json.parseToJsonElement(row.openingIds.orEmpty()).jsonArray.map { it.jsonPrimitive.int }
            val original = row.original.orEmpty().ifEmpty { null }
            val scripts = readScripts(id) ?: original?.let {
                val root = Json.parseToJsonElement(it.removePrefix("\uFEFF")).jsonObject
                ((root["data"] as? JsonObject) ?: root).scriptList()
            }.orEmpty()
            data.roles.add(Role(
                id = id, title = row.title, bio = row.bio.orEmpty(), personality = row.personality.orEmpty(),
                scenario = row.scenario.orEmpty(), examples = row.examples.orEmpty(),
                openings = openings, openingIds = ids.ifEmpty { openings.indices.toList() },
                defaultOpening = row.chosen ?: 0,
                avatar = row.avatar?.takeIf { it.isNotEmpty() }, originalJson = original, scripts = scripts
            ))
        }
        for (row in worldBooks()) {
            val id = row.id
            data.worldBooks[id] = readWorldBook(id, row.title, row.original)
        }
    }

    // 恢复内置脚本只删除更新包，保留全局开关。
    suspend fun saveTavernFrontend(update: PluginPackage?) = commit {
        if (update == null) deleteDeveloperPluginById(TavernCompatibility.id)
        else putDeveloperPlugin(DeveloperPluginRow(TavernCompatibility.id, update.manifest, update.script, false))
    }

    suspend fun saveTavernScopes(scopes: Map<String, JsonObject>) = commit {
        for ((key, value) in scopes) {
            putTavernScope(TavernScopeRow(key, value.toString()))
        }
    }

    suspend fun savePlugin(plugin: PluginPackage) = commit {
        val external = plugin.takeUnless { it.builtIn }
        upsertDeveloperPlugin(DeveloperPluginRow(plugin.id, external?.manifest, external?.script, plugin.enabled))
        putPluginSetting(PluginSettingRow(plugin.id, plugin.defaultEnabled))
    }

    suspend fun setChatPlugin(chat: Int, plugin: String, enabled: Boolean?) = commit {
        if (enabled == null) deleteChatPluginByChatAndPlugin(chat, plugin)
        else putChatPlugin(ChatPluginRow(chat, plugin, enabled))
    }

    fun selectView(chat: Int, choice: ViewChoice?) {
        if (choice == null) write { deletePluginViewByChat(chat) }
        else write { putPluginView(PluginViewRow(chat, choice.pluginId, choice.slot.key)) }
    }

    suspend fun deletePlugin(id: String) = commit {
        deletePluginViewByPlugin(id)
        deleteChatPluginByPlugin(id)
        deletePluginSettingByPlugin(id)
        deleteDeveloperPluginById(id)
    }

    suspend fun saveCharacter(draft: CharacterDraft) = commit {
        val role = draft.role
        upsertLibrary(LibraryRow(role.id, "Character", role.title))
        // 编辑只修改可用字段。原始 JSON 始终保留导入时的内容。
        saveCard(role.id, role.bio, role.personality, role.scenario, role.examples, JsonArray(role.openings.map(::JsonPrimitive)).toString(),
            role.defaultOpening, role.avatar ?: byteArrayOf(), role.originalJson.orEmpty(),
            JsonArray(role.openingIds.map(::JsonPrimitive)).toString())
        putRegexScript(RegexScriptRow(role.id, role.scripts.scriptsJson().toString()))
        draft.book?.let { book ->
            insertLibrary(LibraryRow(book.id, "Book", book.title))
            insertWorldBook(WorldBookRow(book.id, book.originalJson))
        }
        deleteRoleBookByRole(role.id)
        for (book in draft.bookIds) insertRoleBook(RoleBookRow(role.id, book))
    }

    private suspend fun ChatDao.addItem(item: LibraryItem) =
        addMissingLibrary(LibraryRow(item.id, item.kind.name, item.title))

    private suspend fun ChatDao.readBookEdits(data: LibraryData) {
        for (row in editedBooks()) {
            val id = row.id
            val original = data.worldBooks[id]
            val saved = readEntries(id)
            data.worldBooks[id] = WorldBook(id, row.title, original?.restoreMacroKeys(saved) ?: saved,
                original?.originalJson.orEmpty(), row.cover.takeIf { it.isNotEmpty() })
        }
    }

    private suspend fun ChatDao.readEntries(id: String): List<WorldEntry> = buildList {
        val rules = rules(id)?.let { Json.parseToJsonElement(it).jsonArray.map { row -> row.jsonObject.entryRules() } }.orEmpty()
        for (entry in entries(id)) add(WorldEntry(
            entry.title, entry.body,
            Json.parseToJsonElement(entry.keywords).jsonArray.map { it.jsonPrimitive.content },
            entry.constant, entry.enabled, entry.caseSensitive,
            entry.unsupported.ifEmpty { null }, entry.originalRule.ifEmpty { null },
            Json.parseToJsonElement(entry.secondaryKeys).jsonArray.map { it.jsonPrimitive.content },
            KeyCondition.valueOf(entry.keyCondition), entry.scanDepth,
            BookPosition.valueOf(entry.insertionPosition), entry.insertionOrder,
            rules.getOrElse(size) { EntryRules() }
        ))
    }

    // 编辑版与导入原文分别保存。删除最后一个条目后也保留空书。
    suspend fun saveBook(book: WorldBook, added: Set<String>, removed: Set<String>, global: Boolean) = commit {
        upsertLibrary(LibraryRow(book.id, "Book", book.title))
        if (book.originalJson.isNotEmpty()) addMissingWorldBook(WorldBookRow(book.id, book.originalJson))
        putBookEdit(BookEditRow(book.id, book.cover ?: byteArrayOf()))
        writeEntries(book.id, book.entries)
        if (global) addMissingGlobalBook(GlobalBookRow(book.id))
        else deleteGlobalBookByBook(book.id)
        for (id in removed) deleteRoleBookByRoleAndBook(id, book.id)
        for (id in added) insertRoleBook(RoleBookRow(id, book.id))
    }

    private suspend fun ChatDao.writeEntries(id: String, entries: List<WorldEntry>) {
        putBookRules(BookRulesRow(id, JsonArray(entries.map { it.rules.json() }).toString()))
        deleteBookEntryByBook(id)
        entries.forEachIndexed { index, entry ->
            insertBookEntry(BookEntryRow(id, index, entry.title, entry.text,
                JsonArray(entry.keys.map(::JsonPrimitive)).toString(), entry.constant, entry.enabled,
                entry.caseSensitive, entry.unsupported.orEmpty(), entry.originalRule.orEmpty(),
                JsonArray(entry.secondaryKeys.map(::JsonPrimitive)).toString(), entry.condition.name, entry.scanDepth,
                entry.position.name, entry.insertionOrder))
        }
    }

    private suspend fun ChatDao.readProfiles(data: LibraryData) {
        for (row in profiles()) {
            val id = row.id
            data.profiles[id] = if (row.bio == null) Persona(id, row.title)
                else Persona(id, row.title, row.bio, row.avatar?.takeIf { it.isNotEmpty() })
        }
    }

    suspend fun savePersona(profile: Persona, asDefault: Boolean, bookIds: List<String>) = commit {
        upsertLibrary(LibraryRow(profile.id, "Persona", profile.name))
        putPersona(PersonaRow(profile.id, profile.bio, profile.avatar ?: byteArrayOf()))
        deletePersonaBookByPersona(profile.id)
        for (book in bookIds) insertPersonaBook(PersonaBookRow(profile.id, book))
        if (asDefault) putPersonaUse(PersonaUseRow(0, 0, 0, profile.id))
    }

    fun assignChatBooks(chat: Int, selection: ChatBooks) {
        writeTransaction {
            deleteChatBookByChat(chat)
            val linked = selection.linked.toSet()
            for (id in linked + selection.disabled) {
                insertChatBook(ChatBookRow(chat, id, id in linked, id in selection.disabled))
            }
        }
    }

    fun assignPreset(chat: Int, preset: PromptPreset) =
        write { putPresetUse(PresetUseRow(chat, preset.id)) }

    // 写入队列按提交顺序执行，连续编辑时只有最后一次落盘才能显示「已保存」。
    private var submittedPreset by mutableIntStateOf(0)
    private var savedPreset by mutableIntStateOf(0)
    val savingPreset get() = submittedPreset != savedPreset

    fun savePreset(preset: PromptPreset, settings: PromptSettings) {
        val revision = ++submittedPreset
        write {
            savePrompt(preset.id, settings.character, settings.persona, settings.examples, settings.worldBooks, settings.historyLimit,
                preset.title, settings.chatJson(), settings.keepRecent, settings.compression.json())
            savedPreset = revision
        }
    }

    suspend fun deletePreset(preset: PromptPreset) = commit {
        updatePresetUsePreset(PromptPreset.Standard.id, preset.id)
        deletePromptSettingByPreset(preset.id)
    }

    fun saveScanDepth(depth: Int) = write { putPreference(PreferenceRow("scanDepth", depth)) }

    fun assignMemoryModel(slot: Int, id: String?) {
        if (id == null) write { deleteModelUseByChat(slot) }
        else write { putModelUse(ModelUseRow(slot, id)) }
    }

    fun assignPersona(use: PersonaUse, id: String) =
        write { putPersonaUse(PersonaUseRow(use.chat, use.branch, use.node, id)) }

    private suspend fun ChatDao.saveService(service: ChatService) {
        putService(ServiceRow(service.id, service.name, service.url,
            encodeServiceKey(service.url, service.key), service.requiresKey, service.protocol.name))
    }

    fun updateService(service: ChatService) {
        write { saveService(service) }
    }

    private suspend fun ChatDao.saveThinking(id: String, settings: Thinking) {
        putModelThinking(ModelThinkingRow(id,
            settings.levels.joinToString(",") { it.value }, settings.support != null, settings.support?.default?.value,
            settings.chat?.value, settings.compression?.value, settings.organization?.value, settings.title.value))
    }

    fun updateThinking(id: String, settings: Thinking) {
        write { saveThinking(id, settings) }
    }

    fun saveUpdates(settings: UpdatePreferences) {
        write { putUpdateSettings(UpdateSettingsRow(1, settings.automatic, settings.prereleases, settings.checkedAt, settings.ignored)) }
    }

    suspend fun saveCatalog(data: String) = commit {
        putModelCatalog(ModelCatalogRow(1, data))
    }

    fun configureModels(chat: Int?, selectedId: String, setDefault: Boolean, service: ChatService?,
                        models: List<Pair<LibraryItem, ChatModel?>>) {
        writeTransaction {
            if (service != null) saveService(service)
            for ((item, model) in models) {
                putLibrary(LibraryRow(item.id, item.kind.name, item.title))
                if (model == null) continue
                putModelConfig(ModelConfigRow(model.id, model.serviceId, model.modelId, model.capacity, model.maxOutput))
                putModelLimits(ModelLimitsRow(model.id, model.maxInput, model.outputLimit, model.estimated))
                saveThinking(model.id, model.thinking)
            }
            if (chat != null) putModelUse(ModelUseRow(chat, selectedId))
            if (setDefault) putModelUse(ModelUseRow(0, selectedId))
        }
    }

    fun retries(count: Int) = write { putPreference(PreferenceRow("retries", count)) }

    override fun request(chat: Int, snapshot: RequestSnapshot) {
        writeTransaction {
            deleteRequestPartByChat(chat)
            snapshot.scope?.let {
                putRequestScope(RequestScopeRow(chat, it.branch, it.preset, it.endpoint, it.model))
            }
            snapshot.parts.forEachIndexed { index, part ->
                val origins = buildJsonObject {
                    part.origins.forEach { (offset, source) -> put(offset.toString(), source) }
                }
                insertRequestPart(RequestPartRow(chat, index, snapshot.node, snapshot.sentAt, part.role, part.text, part.source, part.speaker, origins.toString(), part.purpose.name))
            }
        }
    }

    // 需要确认写入结果的操作在事务成功后再更新界面或发布事件。
    private suspend fun commit(block: suspend ChatDao.() -> Unit): Boolean {
        val committed = CompletableDeferred<Boolean>()
        val queued = writes.trySend {
            transaction(block)
            committed.complete(true)
        }
        if (queued.isFailure) return false
        return kotlinx.coroutines.selects.select {
            committed.onAwait { it }
            writer.onJoin { false }
        }
    }

    suspend fun delete(item: LibraryItem, replacement: LibraryItem?): Boolean = commit {
        when (item.kind) {
            Kind.Character -> {
                if (replacement != null) {
                    clearRoleOpenings(item.id)
                    updateChatRole(replacement.id, item.id)
                }
                deleteRoleBookByRole(item.id)
                deletePinnedRoleByRole(item.id)
                deleteRegexScriptByOwner(item.id)
                deleteCharacterCardById(item.id)
            }
            Kind.Persona -> {
                if (replacement != null) updatePersonaUsePersona(replacement.id, item.id)
                clearSender(item.id)
                deletePersonaBookByPersona(item.id)
                deletePersonaById(item.id)
            }
            Kind.Book -> {
                deleteRoleBookByBook(item.id)
                deleteGlobalBookByBook(item.id)
                deletePersonaBookByBook(item.id)
                deleteChatBookByBook(item.id)
                deleteWorldBookById(item.id)
                deleteBookEditById(item.id)
                deleteBookRulesByBook(item.id)
                deleteBookEntryByBook(item.id)
            }
            Kind.Model -> {
                deleteModelUseByModel(item.id)
                deleteModelThinkingByModel(item.id)
                deleteModelLimitsByModel(item.id)
                deleteModelConfigById(item.id)
                deleteUnusedServices()
            }
        }
        deleteLibraryById(item.id)
    }

    fun pin(role: Role, pinned: Boolean) {
        if (pinned) write { insertPinnedRole(PinnedRoleRow(role.id)) }
        else write { deletePinnedRoleByRole(role.id) }
    }

    override fun rename(chat: Int, title: String) = write { updateChatTitle(title, chat) }

    override fun clearPersona(use: PersonaUse) = write { deletePersonaUseByChatAndBranchAndNode(use.chat, use.branch, use.node) }

    override suspend fun edit(chat: Int, message: ChatMessage) = commit {
        // 旧扩展仍保存原版本号，正文和版本一起提交后自动失效。
        deleteWebFrameByChatAndMessage(chat, message.id)
        updateMessageBody(message.text, message.contentRevision, chat, message.id)
        for ((owner, data) in message.extensions) {
            putMessageExtension(MessageExtensionRow(chat, message.id, owner, data.basedOnRevision, data.payload))
        }
    }

    override suspend fun saveExtension(chat: Int, message: Int, owner: String, data: MessageExtension) = commit {
        insertMessageExtension(owner, data.payload, chat, message, data.basedOnRevision)
    }

    suspend fun deleteChat(id: Int, replacement: Conversation?) = commit {
        deleteWebFrameByChat(id)
        deleteMessageExtensionByChat(id)
        deleteMessageByChat(id)
        deleteBranchByChat(id)
        deletePersonaUseByChat(id)
        deleteModelUseByChat(id)
        deletePresetUseByChat(id)
        deleteRequestPartByChat(id)
        deleteRequestScopeByChat(id)
        deleteChatBookByChat(id)
        deleteChatSummaryByChat(id)
        deleteChatPluginByChat(id)
        deletePluginViewByChat(id)
        deleteChatById(id)
        // 删除最后一条会话时原子地补一条空会话。
        if (replacement != null) insertChat(initial(replacement))
    }

    private class InitialBranch(val id: Int, val messages: List<ChatMessage>, val opening: Int)

    private class Initial(
        val id: Int, val role: Role, val title: String, val time: String, val active: Int,
        val paths: List<InitialBranch>, val persona: String?, val model: String?, val preset: PromptPreset
    )

    private fun initial(chat: Conversation) = Initial(
        chat.id, chat.role, chat.storedTitle, chat.time, chat.active.id,
        chat.branches.map { InitialBranch(it.id, it.messages.toList(), it.opening) },
        chat.library.personas[PersonaUse(chat.id)], chat.library.models[chat.id], chat.preset
    )

    private suspend fun ChatDao.insertChat(chat: Initial) {
        insertChat(chat.id, chat.role.id, chat.title, chat.time, chat.active)
        if (chat.persona != null) insertPersonaUse(PersonaUseRow(chat.id, 0, 0, chat.persona))
        if (chat.model != null) insertModelUse(ModelUseRow(chat.id, chat.model))
        insertPresetUse(PresetUseRow(chat.id, chat.preset.id))
        for (branch in chat.paths) {
            insertBranch(BranchRow(chat.id, branch.id, branch.messages.lastOrNull()?.id ?: 0, "", false, 0, branch.opening, 0))
            for (message in branch.messages) saveMessage(chat.id, message)
        }
    }

    fun insert(chats: List<Conversation>) {
        val rows = chats.map(::initial)
        writeTransaction {
            // 每次插入递增 recent，倒序写入才能让列表首项仍是最近打开的会话。
            for (row in rows.asReversed()) insertChat(row)
        }
    }

    fun open(id: Int, time: String) = write { updateChatRecent(time, id) }
    override fun select(chat: Int, id: Int, node: Int, visited: Long) {
        writeTransaction {
            updateChatActive(id, node, chat)
            updateBranchVisited(visited, node, chat, id)
        }
    }
    fun clearWebFrames() = write { deleteWebFrame() }

    suspend fun webFrame(key: WebFrameKey, html: String): ByteArray? {
        val result = CompletableDeferred<ByteArray?>()
        val queued = writes.trySend {
            result.complete(store().picture(key.chat, key.branch, key.message, key.index, key.revision, html))
        }
        if (queued.isFailure) return null
        return kotlinx.coroutines.selects.select {
            result.onAwait { it }
            writer.onJoin { null }
        }
    }

    fun trimWebFrames(limit: Int) = write { trimFrames(limit) }

    fun saveWebFrame(key: WebFrameKey, size: WebFrameSize, html: String, picture: ByteArray, limit: Int) {
        writeTransaction {
            insertWebFrame(key.branch, key.index, size.width, size.height, size.replyHeight, size.layout, html, picture,
                key.chat, key.message, key.revision)
            trimFrames(limit)
        }
    }

    fun pageHeight(value: IntRange) = write { setPageHeight(value.first, value.last) }
    fun preference(name: String, value: Boolean) = preference(name, if (value) 1 else 0)
    fun preference(name: String, value: Int) = write { putPreference(PreferenceRow(name, value)) }
    override fun draft(chat: Int, id: Int, text: String) = write { updateBranchDraft(text, chat, id) }

    override fun updateReply(chat: Int, message: ChatMessage) {
        if (message.interrupted || message.extensions.isEmpty()) return write { updateReply(message.text, message.interrupted, chat, message.id) }
        writeTransaction {
            updateReply(message.text, message.interrupted, chat, message.id)
            for ((owner, value) in message.extensions) {
                putMessageExtension(MessageExtensionRow(chat, message.id, owner, value.basedOnRevision, value.payload))
            }
        }
    }

    override fun reject(chat: Int, branch: Branch, user: Int) {
        val parent = branch.messages.lastOrNull()?.id ?: 0
        val draft = branch.draft
        writeTransaction {
            deleteMessageByChatAndId(chat, user)
            updateBranchTip(parent, draft, chat, branch.id)
        }
    }

    private suspend fun ChatDao.insertSummary(chat: Int, branch: Int, summary: MemorySummary) {
        insertChatSummary(ChatSummaryRow(chat, branch, summary.version, summary.at,
            summary.covered, summary.baseVersion, summary.text))
    }

    override suspend fun saveSummary(chat: Int, branch: Int, summary: MemorySummary) = commit {
        insertSummary(chat, branch, summary)
    }

    override fun saveBranch(
        chat: Int,
        branch: Branch,
        message: ChatMessage?,
        select: Boolean,
        clearDraftOf: Int?,
        inherited: Map<PersonaUse, String>,
        copyHistory: Boolean
    ) {
        // 入队前读取可变状态，避免后台执行时读到下一次编辑的草稿或分支末尾。
        val tip = branch.messages.lastOrNull()?.id ?: 0
        val draft = branch.draft
        val waiting = branch.awaitingFirstChunk
        val visited = branch.visited
        val position = branch.position
        val opening = branch.opening
        val summaries = if (copyHistory) branch.summaries.toList() else emptyList()
        val owner = tavernPageOwner(branch.id)
        val changes = if (copyHistory) branch.messages.mapNotNull { node ->
            node.extensions[owner]?.let { node.id to it }
        } else emptyList()
        writeTransaction {
            if (message != null) saveMessage(chat, message)
            putBranch(BranchRow(chat, branch.id, tip, draft, waiting, visited, opening, position))
            if (select) activateBranch(branch.id, chat)
            for (summary in summaries) insertSummary(chat, branch.id, summary)
            for ((id, change) in changes) {
                addMissingMessageExtension(MessageExtensionRow(chat, id, owner, change.basedOnRevision, change.payload))
            }
            if (clearDraftOf != null) clearDraft(chat, clearDraftOf)
            for ((use, persona) in inherited) {
                insertPersonaUse(PersonaUseRow(chat, branch.id, use.node, persona))
            }
        }
    }

    private suspend fun ChatDao.saveMessage(chat: Int, message: ChatMessage) {
        addMissingMessage(MessageRow(chat, message.id, message.parentId, message.fromUser, message.text, message.interrupted, message.contentRevision,
            message.senderId.orEmpty()))
        for ((owner, value) in message.extensions) {
            addMissingMessageExtension(MessageExtensionRow(chat, message.id, owner, value.basedOnRevision, value.payload))
        }
    }
}
