package io.github.kineks0_0.luminaweave.data.local

import androidx.compose.runtime.*
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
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

internal class ChatStore(path: String) : ConversationStore {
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

    private val writes = Channel<SQLiteConnection.() -> Unit>(Channel.UNLIMITED)
    val loaded = CompletableDeferred<Saved?>()
    var failed by mutableStateOf(false)
        private set

    // 草稿、发送和流式正文按操作顺序落盘，避免旧内容覆盖后续操作。
    private val writer = CoroutineScope(Dispatchers.IO).launch {
        try {
            val builtIns = readBuiltInPlugins()
            BundledSQLiteDriver().open(path).use { db ->
                db.execSQL("PRAGMA journal_mode = WAL")
                db.createTables()
                // 新列、旧数据回填和版本号一起提交，完成后才允许界面写入。
                val saved = db.transaction {
                    val version = db.prepare("PRAGMA user_version").use { it.step(); it.getInt(0) }
                    db.upgrade(version)
                    db.restore(version, builtIns)
                }
                loaded.complete(saved)
                for (write in writes) db.write()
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

    private fun SQLiteConnection.createTables() {
        execSQL("CREATE TABLE IF NOT EXISTS tavern_scope(scope TEXT PRIMARY KEY, payload TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS plugin_view(chat INTEGER PRIMARY KEY, plugin TEXT, slot TEXT)")
        execSQL("""CREATE TABLE IF NOT EXISTS developer_plugin(
            id TEXT PRIMARY KEY, manifest TEXT, script TEXT, enabled INTEGER)""")
        execSQL("CREATE TABLE IF NOT EXISTS plugin_setting(plugin TEXT PRIMARY KEY, defaultEnabled INTEGER)")
        execSQL("CREATE TABLE IF NOT EXISTS chat_plugin(chat INTEGER, plugin TEXT, enabled INTEGER, PRIMARY KEY(chat,plugin))")
        execSQL("""CREATE TABLE IF NOT EXISTS chat(
            id INTEGER PRIMARY KEY, role TEXT, title TEXT, time TEXT, recent INTEGER, active INTEGER, node INTEGER)""")
        execSQL("""CREATE TABLE IF NOT EXISTS branch(
            chat INTEGER, id INTEGER, tip INTEGER, draft TEXT, waiting INTEGER, PRIMARY KEY(chat,id))""")
        execSQL("""CREATE TABLE IF NOT EXISTS message(
            chat INTEGER, id INTEGER, parent INTEGER, fromUser INTEGER, body TEXT,
            interrupted INTEGER, PRIMARY KEY(chat,id))""")
        execSQL("""CREATE TABLE IF NOT EXISTS web_frame(
            chat INTEGER, branch INTEGER, message INTEGER, revision INTEGER, page INTEGER,
            width INTEGER, height INTEGER, replyHeight INTEGER, layout TEXT, html TEXT, picture BLOB,
            PRIMARY KEY(chat,branch,message,page))""")
        execSQL("CREATE TABLE IF NOT EXISTS preference(name TEXT PRIMARY KEY, enabled INTEGER)")
        execSQL("CREATE TABLE IF NOT EXISTS library(id TEXT PRIMARY KEY, kind TEXT, title TEXT)")
        execSQL("""CREATE TABLE IF NOT EXISTS character_card(id TEXT PRIMARY KEY, bio TEXT, personality TEXT,
            scenario TEXT, examples TEXT, openings TEXT, chosen INTEGER, avatar BLOB, original TEXT)""")
        execSQL("CREATE TABLE IF NOT EXISTS regex_script(owner TEXT PRIMARY KEY, scripts TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS book_rules(book TEXT PRIMARY KEY, rules TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS world_book(id TEXT PRIMARY KEY, original TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS book_edit(id TEXT PRIMARY KEY, cover BLOB)")
        execSQL("""CREATE TABLE IF NOT EXISTS book_entry(book TEXT, position INTEGER,
            title TEXT, body TEXT, keywords TEXT, constant INTEGER, enabled INTEGER, caseSensitive INTEGER,
            unsupported TEXT, originalRule TEXT, PRIMARY KEY(book,position))""")
        execSQL("CREATE TABLE IF NOT EXISTS persona(id TEXT PRIMARY KEY, bio TEXT, avatar BLOB)")
        execSQL("CREATE TABLE IF NOT EXISTS preset_use(chat INTEGER PRIMARY KEY, preset TEXT)")
        execSQL("""CREATE TABLE IF NOT EXISTS prompt_setting(preset TEXT PRIMARY KEY, character INTEGER,
            persona INTEGER, examples INTEGER, books INTEGER, depth INTEGER, historyLimit INTEGER)""")
        execSQL("CREATE TABLE IF NOT EXISTS role_book(role TEXT, book TEXT, PRIMARY KEY(role,book))")
        execSQL("""CREATE TABLE IF NOT EXISTS persona_use(chat INTEGER, branch INTEGER,
            node INTEGER, persona TEXT, PRIMARY KEY(chat,branch,node))""")
        execSQL("CREATE TABLE IF NOT EXISTS model_use(chat INTEGER PRIMARY KEY, model TEXT)")
        execSQL("""CREATE TABLE IF NOT EXISTS service(id TEXT PRIMARY KEY, name TEXT, url TEXT,
            credential BLOB, requiresKey INTEGER)""")
        execSQL("""CREATE TABLE IF NOT EXISTS model_config(id TEXT PRIMARY KEY, service TEXT, model TEXT,
            capacity INTEGER, maxOutput INTEGER, UNIQUE(service, model))""")
        execSQL("CREATE TABLE IF NOT EXISTS model_limits(model TEXT PRIMARY KEY, maxInput INTEGER, outputLimit INTEGER, estimated INTEGER)")
        execSQL("""CREATE TABLE IF NOT EXISTS update_settings(id INTEGER PRIMARY KEY,
            automatic INTEGER, prereleases INTEGER, checkedAt INTEGER, ignored TEXT)""")
        execSQL("CREATE TABLE IF NOT EXISTS model_catalog(id INTEGER PRIMARY KEY, data TEXT)")
        execSQL("""CREATE TABLE IF NOT EXISTS model_thinking(model TEXT PRIMARY KEY, levels TEXT, detected INTEGER,
            defaultLevel TEXT, chat TEXT, compression TEXT, organization TEXT, title TEXT)""")
        execSQL("""CREATE TABLE IF NOT EXISTS request_part(chat INTEGER, position INTEGER, node INTEGER,
            sentAt INTEGER, role TEXT, body TEXT, source TEXT, PRIMARY KEY(chat,position))""")
    }

    private fun SQLiteConnection.upgrade(version: Int) {
        if (version < 1) {
            execSQL("ALTER TABLE message ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
            execSQL("ALTER TABLE branch ADD COLUMN visited INTEGER NOT NULL DEFAULT 0")
            execSQL("CREATE TABLE pinned_role(role TEXT PRIMARY KEY)")
            execSQL("""CREATE TABLE message_extension(chat INTEGER, message INTEGER, owner TEXT,
                revision INTEGER, payload TEXT, PRIMARY KEY(chat,message,owner))""")
            execSQL("UPDATE chat SET title='' WHERE title='新会话'")
            execSQL("PRAGMA user_version = 1")
        }
        if (version < 2) {
            execSQL("ALTER TABLE branch ADD COLUMN opening INTEGER NOT NULL DEFAULT -2")
            execSQL("ALTER TABLE branch ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
            execSQL("""UPDATE branch SET position=chat.node FROM chat
                WHERE chat.id=branch.chat AND chat.active=branch.id""")
            execSQL("PRAGMA user_version = 2")
        }
        if (version < 3) {
            execSQL("ALTER TABLE request_part ADD COLUMN speaker TEXT NOT NULL DEFAULT ''")
            execSQL("ALTER TABLE request_part ADD COLUMN origins TEXT NOT NULL DEFAULT '{}'")
            execSQL("PRAGMA user_version = 3")
        }
        if (version < 4) {
            execSQL("ALTER TABLE character_card ADD COLUMN openingIds TEXT NOT NULL DEFAULT '[]'")
            execSQL("ALTER TABLE message ADD COLUMN sender TEXT")
            execSQL("PRAGMA user_version = 4")
        }
        if (version < 5) {
            // 旧库的角色关联保持原样，其他来源由用户首次启用时写入。
            execSQL("CREATE TABLE IF NOT EXISTS global_book(book TEXT PRIMARY KEY)")
            execSQL("CREATE TABLE IF NOT EXISTS persona_book(persona TEXT, book TEXT, PRIMARY KEY(persona,book))")
            execSQL("""CREATE TABLE IF NOT EXISTS chat_book(chat INTEGER, book TEXT, linked INTEGER,
                disabled INTEGER, PRIMARY KEY(chat,book))""")
            execSQL("PRAGMA user_version = 5")
        }
        if (version < 6) {
            execSQL("ALTER TABLE book_entry ADD COLUMN secondaryKeys TEXT NOT NULL DEFAULT '[]'")
            execSQL("ALTER TABLE book_entry ADD COLUMN keyCondition TEXT NOT NULL DEFAULT 'AnyOf'")
            execSQL("ALTER TABLE book_entry ADD COLUMN scanDepth INTEGER")
            execSQL("PRAGMA user_version = 6")
        }
        if (version < 7) {
            execSQL("ALTER TABLE book_entry ADD COLUMN insertionPosition TEXT NOT NULL DEFAULT 'Default'")
            execSQL("ALTER TABLE book_entry ADD COLUMN insertionOrder REAL")
            migrateEditedBooks(version)
            execSQL("PRAGMA user_version = 7")
        }
        if (version < 8) {
            execSQL("ALTER TABLE prompt_setting ADD COLUMN title TEXT")
            execSQL("ALTER TABLE prompt_setting ADD COLUMN blocks TEXT")
            execSQL("PRAGMA user_version = 8")
        }
        if (version < 9) {
            execSQL("ALTER TABLE prompt_setting ADD COLUMN keepRecent INTEGER NOT NULL DEFAULT 20")
            execSQL("""CREATE TABLE IF NOT EXISTS chat_summary(chat INTEGER, branch INTEGER, version INTEGER,
                atCount INTEGER, covered INTEGER, baseVersion INTEGER, body TEXT, PRIMARY KEY(chat,branch,version))""")
            execSQL("PRAGMA user_version = 9")
        }
        if (version < 10) {
            execSQL("ALTER TABLE prompt_setting ADD COLUMN compression TEXT")
            execSQL("""CREATE TABLE IF NOT EXISTS request_scope(chat INTEGER PRIMARY KEY, branch INTEGER,
                preset TEXT, endpoint TEXT, model TEXT)""")
            execSQL("PRAGMA user_version = 10")
        }
        if (version < 11) {
            execSQL("ALTER TABLE service ADD COLUMN protocol TEXT NOT NULL DEFAULT 'ChatCompletions'")
            execSQL("UPDATE request_scope SET endpoint = endpoint || '/chat/completions'")
            execSQL("PRAGMA user_version = 11")
        }
        if (version < 12) {
            // 旧版仅会话原文使用非系统角色，且本轮输入始终位于最后。
            execSQL("ALTER TABLE request_part ADD COLUMN purpose TEXT NOT NULL DEFAULT 'Fixed'")
            execSQL("""UPDATE request_part SET purpose = CASE
                WHEN role='user' AND position=(SELECT MAX(p.position) FROM request_part p WHERE p.chat=request_part.chat) THEN 'Turn'
                WHEN role!='system' THEN 'History'
                WHEN source LIKE '世界书%' THEN 'WorldBook'
                WHEN source LIKE '记忆摘要%' THEN 'Summary'
                WHEN source='示例对话' THEN 'Example'
                ELSE 'Fixed' END""")
            execSQL("PRAGMA user_version = 12")
        }
        if (version < 13) {
            if (version >= 7) migrateEditedBooks(version)
            execSQL("PRAGMA user_version = 13")
        }
        if (version < 14) {
            // 任一旧会话启用过酒馆兼容，升级后全局启用。其他插件仍按会话设置。
            execute("""INSERT OR IGNORE INTO preference(name, enabled)
                SELECT 'tavernEnabled', MAX(enabled) FROM chat_plugin WHERE plugin=? GROUP BY plugin""",
                TavernCompatibility.id)
            execute("DELETE FROM chat_plugin WHERE plugin=?", TavernCompatibility.id)
            execSQL("PRAGMA user_version = 14")
        }
    }

    private fun SQLiteConnection.restore(previousVersion: Int, builtIns: List<PluginPackage>): Saved {
        val library = readLibrary()
        val chats = mutableListOf<SavedChat>()
        prepare("SELECT id, role, title, time, active, node FROM chat ORDER BY recent DESC").use { rows ->
            while (rows.step()) {
                val id = rows.getInt(0)
                val role = library.role(rows.getText(1))
                val chat = SavedChat(
                    id = id,
                    role = role,
                    title = rows.getText(2),
                    time = rows.getText(3),
                    paths = readBranches(id, role, library, previousVersion < 4),
                    selectedBranchId = rows.getInt(4),
                    node = rows.getInt(5),
                    lastRequest = readLastRequest(id)
                )
                chats.add(chat)
            }
        }
        val prefs = mutableMapOf<String, Int>()
        prepare("SELECT name, enabled FROM preference").use {
            while (it.step()) prefs[it.getText(0)] = it.getInt(1)
        }
        library.bookBudget = prefs["bookBudget"] ?: 0
        library.recursionSteps = prefs["recursionSteps"] ?: 0
        library.globalScripts = readScripts("") ?: emptyList()
        library.retries = prefs["retries"] ?: 1
        library.tokenUnit = TokenUnit.entries[prefs["tokenUnit"] ?: 0]
        val updates = prepare("SELECT automatic, prereleases, checkedAt, ignored FROM update_settings WHERE id=1").use {
            if (it.step()) UpdatePreferences(it.getBoolean(0), it.getBoolean(1), it.getLong(2), it.getText(3))
            else UpdatePreferences()
        }
        val catalog = prepare("SELECT data FROM model_catalog WHERE id=1").use { if (it.step()) it.getText(0) else null }
        library.scanDepth = prefs["scanDepth"] ?: if (previousVersion in 1..5) migrateScanDepth(library) else library.scanDepth
        val plugins = builtIns.toMutableList()
        prepare("""SELECT p.id,p.manifest,p.script,p.enabled,s.defaultEnabled FROM developer_plugin p
            LEFT JOIN plugin_setting s ON p.id=s.plugin ORDER BY p.rowid""").use { rows ->
            while (rows.step()) {
                val id = rows.getText(0)
                val enabled = rows.getBoolean(3)
                val defaultEnabled = !rows.isNull(4) && rows.getBoolean(4)
                val index = builtIns.indexOfFirst { it.id == id }
                if (index >= 0) {
                    plugins[index] = builtIns[index].copy(enabled = enabled, defaultEnabled = defaultEnabled)
                } else if (!rows.isNull(1)) {
                    plugins.add(PluginPackage(rows.getText(1), rows.getText(2), enabled, defaultEnabled))
                }
            }
        }
        val overrides = mutableMapOf<Pair<String, Int>, Boolean>()
        prepare("SELECT plugin,chat,enabled FROM chat_plugin").use { rows ->
            while (rows.step()) overrides[rows.getText(0) to rows.getInt(1)] = rows.getBoolean(2)
        }
        val views = mutableMapOf<Int, ViewChoice>()
        prepare("SELECT chat,plugin,slot FROM plugin_view").use { rows ->
            while (rows.step()) {
                val slot = ViewSlot.entries.firstOrNull { it.key == rows.getText(2) } ?: continue
                views[rows.getInt(0)] = ViewChoice(rows.getText(1), slot)
            }
        }
        val scopes = mutableMapOf<String, JsonObject>()
        prepare("SELECT scope,payload FROM tavern_scope").use { rows ->
            while (rows.step()) scopes[rows.getText(0)] = Json.parseToJsonElement(rows.getText(1)).jsonObject
        }
        // 启动时只读尺寸，图片等进入视口再读。
        val frames = mutableMapOf<WebFrameKey, WebFrameSize>()
        val webPreferences = WebPreferences.read(prefs)
        if (webPreferences.preview.enabled) {
            prepare("SELECT chat,branch,message,revision,page,width,height,replyHeight,layout,length(picture) FROM web_frame ORDER BY rowid").use {
                while (it.step()) {
                    val key = WebFrameKey(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4))
                    frames[key] = WebFrameSize(it.getInt(5), it.getInt(6), it.getInt(7), it.getText(8), it.getInt(9))
                }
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
    private fun SQLiteConnection.migrateScanDepth(library: LibraryData): Int {
        val default = library.preset(0)
        val preset = (listOf(default) + PromptPreset.builtIns).firstOrNull { library.settingsFor(it).worldBooks } ?: default
        val depth = prepare("SELECT depth FROM prompt_setting WHERE preset=?").use {
            it.bindText(1, preset.id)
            if (it.step()) it.getInt(0) else 5
        } + 1
        execute("INSERT INTO preference VALUES('scanDepth',?)", depth)
        return depth
    }

    private fun SQLiteConnection.readMessages(chatId: Int): MutableMap<Int, ChatMessage> {
        val messages = mutableMapOf<Int, ChatMessage>()
        val extensions = mutableMapOf<Int, MutableMap<String, MessageExtension>>()
        prepare("SELECT message,owner,revision,payload FROM message_extension WHERE chat=?").use { rows ->
            rows.bindInt(1, chatId)
            while (rows.step()) {
                val data = extensions.getOrPut(rows.getInt(0)) { mutableMapOf() }
                data[rows.getText(1)] = MessageExtension(rows.getInt(2), rows.getText(3))
            }
        }
        prepare("SELECT id, parent, fromUser, body, interrupted, revision, sender FROM message WHERE chat=?").use { rows ->
            rows.bindInt(1, chatId)
            while (rows.step()) {
                val message = ChatMessage(
                    id = rows.getInt(0),
                    parentId = rows.getInt(1),
                    fromUser = rows.getBoolean(2),
                    text = rows.getText(3),
                    interrupted = rows.getBoolean(4),
                    contentRevision = rows.getInt(5),
                    extensions = extensions[rows.getInt(0)].orEmpty(),
                    senderId = if (rows.isNull(6)) null else rows.getText(6)
                )
                messages[message.id] = message
            }
        }
        return messages
    }

    /** 分支只保存末条消息的 ID。沿父节点回到起点，再反转为阅读顺序，共同历史只读一次。 */
    private fun SQLiteConnection.readBranches(chatId: Int, role: Role, library: LibraryData, legacy: Boolean): List<Branch> {
        val messages = readMessages(chatId)
        val branches = mutableListOf<Branch>()
        prepare("SELECT id,tip,draft,waiting,visited,opening,position FROM branch WHERE chat=? ORDER BY id").use { rows ->
            rows.bindInt(1, chatId)
            while (rows.step()) {
                val path = mutableListOf<ChatMessage>()
                var node = rows.getInt(1)
                while (node != 0) {
                    val message = messages.getValue(node)
                    path.add(message)
                    node = message.parentId
                }
                val id = rows.getInt(0)
                var opening = rows.getInt(5)
                if (legacy) {
                    val initial = library.personas[PersonaUse(chatId)]
                    // 节点上的身份切换从下一条消息起生效。共同历史沿用原分支的发言人。
                    var sender = library.personas[PersonaUse(chatId, id)] ?: initial
                    for (i in path.indices.reversed()) {
                        val message = path[i]
                        if (message.fromUser && message.senderId == null) {
                            path[i] = message.copy(senderId = sender.orEmpty())
                            messages[message.id] = path[i]
                            execute("UPDATE message SET sender=? WHERE chat=? AND id=?", sender.orEmpty(), chatId, message.id)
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
                    if (opening != rows.getInt(5)) execute("UPDATE branch SET opening=? WHERE chat=? AND id=?", opening, chatId, id)
                }
                branches.add(Branch(id, path.asReversed(), rows.getText(2), rows.getBoolean(3),
                    rows.getLong(4), opening, rows.getInt(6)))
            }
        }
        val byId = branches.associateBy { it.id }
        prepare("""SELECT branch,version,atCount,covered,baseVersion,body FROM chat_summary
            WHERE chat=? ORDER BY branch,version""").use { rows ->
            rows.bindInt(1, chatId)
            while (rows.step()) byId.getValue(rows.getInt(0)).summaries.add(MemorySummary(
                rows.getInt(1), rows.getInt(2), rows.getInt(3),
                if (rows.isNull(4)) null else rows.getInt(4), rows.getText(5)))
        }
        return branches
    }

    private fun SQLiteConnection.readLastRequest(chatId: Int): RequestSnapshot? {
        prepare("SELECT node,sentAt,role,body,source,speaker,origins,purpose FROM request_part WHERE chat=? ORDER BY position").use { rows ->
            rows.bindInt(1, chatId)
            if (!rows.step()) return null
            val node = rows.getInt(0)
            val sentAt = rows.getLong(1)
            val parts = mutableListOf<PromptPart>()
            do {
                val origins = Json.parseToJsonElement(rows.getText(6)).jsonObject.entries.associate {
                    it.key.toInt() to it.value.jsonPrimitive.content
                }
                parts.add(PromptPart(rows.getText(2), rows.getText(3), rows.getText(4), rows.getText(5), origins,
                    PromptPurpose.valueOf(rows.getText(7))))
            } while (rows.step())
            val scope = prepare("SELECT branch,preset,endpoint,model FROM request_scope WHERE chat=?").use {
                it.bindInt(1, chatId)
                if (it.step()) RequestScope(it.getInt(0), it.getText(1), it.getText(2), it.getText(3)) else null
            }
            return RequestSnapshot(node, sentAt, parts, scope)
        }
    }

    private fun SQLiteConnection.readLibrary(): LibraryData {
        val data = LibraryData()
        prepare("SELECT id,kind,title FROM library ORDER BY rowid").use {
            while (it.step()) data.items.add(LibraryItem(it.getText(0), Kind.valueOf(it.getText(1)), it.getText(2)))
        }
        if (data.items.isEmpty()) {
            data.seed()
            data.items.forEach { addItem(it) }
        } else {
            readCards(data)
            readProfiles(data)
            readBookEdits(data)
            readBookLinks(data)
            prepare("SELECT role,book FROM role_book ORDER BY rowid").use {
                while (it.step()) data.books.add(data.role(it.getText(0)) to it.getText(1))
            }
            prepare("SELECT role FROM pinned_role ORDER BY rowid").use {
                while (it.step()) data.pinned.add(data.role(it.getText(0)))
            }
        }
        prepare("SELECT chat,branch,node,persona FROM persona_use").use {
            while (it.step()) data.personas[PersonaUse(it.getInt(0), it.getInt(1), it.getInt(2))] = it.getText(3)
        }
        prepare("SELECT chat,preset FROM preset_use").use {
            while (it.step()) data.presetIds[it.getInt(0)] = it.getText(1)
        }
        prepare("""SELECT preset,character,persona,examples,books,historyLimit,title,blocks,keepRecent,compression
            FROM prompt_setting ORDER BY rowid""").use {
            while (it.step()) {
                val id = it.getText(0)
                if (PromptPreset.builtIns.none { preset -> preset.id == id }) data.presets.add(PromptPreset(id, it.getText(6)))
                val books = it.getBoolean(4)
                val limit = it.getInt(5)
                data.settings[id] = if (it.isNull(7)) {
                    PromptSettings(it.getBoolean(1), it.getBoolean(2), it.getBoolean(3), books, limit)
                } else {
                    readPromptSettings(it.getText(7), limit, books, it.getInt(8), if (it.isNull(9)) null else it.getText(9))
                }
            }
        }
        prepare("SELECT chat,model FROM model_use").use {
            while (it.step()) data.models[it.getInt(0)] = it.getText(1)
        }
        prepare("SELECT id,name,url,credential,requiresKey,protocol FROM service").use {
            while (it.step()) {
                val url = it.getText(2)
                data.services[it.getText(0)] = ChatService(it.getText(0), it.getText(1), url,
                    decodeServiceKey(url, it.getBlob(3)), it.getBoolean(4), protocol = ServiceProtocol.valueOf(it.getText(5)))
            }
        }
        prepare("""SELECT m.id,m.service,m.model,m.capacity,m.maxOutput,t.levels,t.detected,t.defaultLevel,
            t.chat,t.compression,t.organization,t.title,l.maxInput,l.outputLimit,l.estimated FROM model_config m
            LEFT JOIN model_thinking t ON m.id=t.model LEFT JOIN model_limits l ON m.id=l.model""").use {
            while (it.step()) {
                val service = it.getText(1)
                val model = it.getText(2)
                val preset = data.services[service]?.preset?.models?.find { entry -> entry.id == model }
                val thinking = if (it.isNull(5)) Thinking(preset?.effort) else {
                    fun effort(index: Int) = if (it.isNull(index)) null else Effort.from(it.getText(index))
                    val levels = it.getText(5).split(',').mapNotNull(Effort::from)
                    val detected = it.getBoolean(6)
                    Thinking(if (detected) EffortSupport(levels, effort(7)) else null,
                        if (detected) emptyList() else levels, effort(8), effort(9), effort(10), effort(11) ?: Effort.None)
                }
                data.configs[it.getText(0)] = ChatModel(it.getText(0), service, model, it.getInt(3), it.getInt(4), thinking,
                    if (it.isNull(12)) null else it.getInt(12), if (it.isNull(13)) null else it.getInt(13), it.getBoolean(14))
            }
        }
        return data
    }

    private fun SQLiteConnection.readBookLinks(data: LibraryData) {
        prepare("SELECT book FROM global_book ORDER BY rowid").use { rows ->
            while (rows.step()) data.globalBooks.add(rows.getText(0))
        }
        prepare("SELECT persona,book FROM persona_book ORDER BY rowid").use { rows ->
            while (rows.step()) {
                val id = rows.getText(0)
                data.personaBooks[id] = data.personaBooks[id].orEmpty() + rows.getText(1)
            }
        }
        prepare("SELECT chat,book,linked,disabled FROM chat_book ORDER BY rowid").use { rows ->
            while (rows.step()) {
                val id = rows.getInt(0)
                val book = rows.getText(1)
                val use = data.chatBooks[id] ?: ChatBooks()
                data.chatBooks[id] = ChatBooks(
                    if (rows.getBoolean(2)) use.linked + book else use.linked,
                    if (rows.getBoolean(3)) use.disabled + book else use.disabled
                )
            }
        }
    }

    private fun SQLiteConnection.readScripts(owner: String) =
        prepare("SELECT scripts FROM regex_script WHERE owner=?").use {
            it.bindText(1, owner)
            if (it.step()) Json.parseToJsonElement(it.getText(0)).scripts() else null
        }

    fun saveScripts(owner: String, scripts: List<RegexScript>) =
        write("INSERT OR REPLACE INTO regex_script VALUES(?,?)", owner, scripts.scriptsJson().toString())

    private fun SQLiteConnection.readCards(data: LibraryData) {
        prepare("""SELECT l.id,l.title,c.bio,c.personality,c.scenario,c.examples,c.openings,c.chosen,c.avatar,c.original,c.openingIds
            FROM library l LEFT JOIN character_card c ON c.id=l.id WHERE l.kind='Character' ORDER BY l.rowid""").use { row ->
            while (row.step()) {
                val id = row.getText(0)
                if (id == Role.Assistant.id && row.isNull(2)) {
                    val role = Role.Assistant
                    data.roles.add(readScripts(id)?.let { role.copy(scripts = it) } ?: role)
                    continue
                }
                val openings = Json.parseToJsonElement(row.getText(6)).jsonArray.map { it.jsonPrimitive.content }
                val ids = Json.parseToJsonElement(row.getText(10)).jsonArray.map { it.jsonPrimitive.int }
                val original = row.getText(9).ifEmpty { null }
                val scripts = readScripts(id) ?: original?.let {
                    val root = Json.parseToJsonElement(it.removePrefix("\uFEFF")).jsonObject
                    ((root["data"] as? JsonObject) ?: root).scriptList()
                }.orEmpty()
                data.roles.add(Role(
                    id = id, title = row.getText(1), bio = row.getText(2), personality = row.getText(3),
                    scenario = row.getText(4), examples = row.getText(5),
                    openings = openings, openingIds = ids.ifEmpty { openings.indices.toList() },
                    defaultOpening = row.getInt(7),
                    avatar = row.getBlob(8).takeIf { it.isNotEmpty() }, originalJson = original, scripts = scripts
                ))
            }
        }
        prepare("SELECT w.id,l.title,w.original FROM world_book w JOIN library l ON l.id=w.id").use { row ->
            while (row.step()) {
                val id = row.getText(0)
                data.worldBooks[id] = readWorldBook(id, row.getText(1), row.getText(2))
            }
        }
    }

    // 恢复内置脚本只删除更新包，保留全局开关。
    suspend fun saveTavernFrontend(update: PluginPackage?) = commit {
        if (update == null) execute("DELETE FROM developer_plugin WHERE id=?", TavernCompatibility.id)
        else execute("INSERT OR REPLACE INTO developer_plugin VALUES(?,?,?,?)",
            TavernCompatibility.id, update.manifest, update.script, false)
    }

    suspend fun saveTavernScopes(scopes: Map<String, JsonObject>) = commit {
        for ((key, value) in scopes) {
            execute("INSERT OR REPLACE INTO tavern_scope VALUES(?,?)", key, value.toString())
        }
    }

    suspend fun savePlugin(plugin: PluginPackage) = commit {
        val external = plugin.takeUnless { it.builtIn }
        execute("""INSERT INTO developer_plugin VALUES(?,?,?,?) ON CONFLICT(id) DO UPDATE SET
            manifest=excluded.manifest, script=excluded.script, enabled=excluded.enabled""",
            plugin.id, external?.manifest, external?.script, plugin.enabled)
        execute("INSERT OR REPLACE INTO plugin_setting(plugin,defaultEnabled) VALUES(?,?)", plugin.id, plugin.defaultEnabled)
    }

    suspend fun setChatPlugin(chat: Int, plugin: String, enabled: Boolean?) = commit {
        if (enabled == null) execute("DELETE FROM chat_plugin WHERE chat=? AND plugin=?", chat, plugin)
        else execute("INSERT OR REPLACE INTO chat_plugin VALUES(?,?,?)", chat, plugin, enabled)
    }

    fun selectView(chat: Int, choice: ViewChoice?) {
        if (choice == null) write("DELETE FROM plugin_view WHERE chat=?", chat)
        else write("INSERT OR REPLACE INTO plugin_view VALUES(?,?,?)", chat, choice.pluginId, choice.slot.key)
    }

    suspend fun deletePlugin(id: String) = commit {
        execute("DELETE FROM plugin_view WHERE plugin=?", id)
        execute("DELETE FROM chat_plugin WHERE plugin=?", id)
        execute("DELETE FROM plugin_setting WHERE plugin=?", id)
        execute("DELETE FROM developer_plugin WHERE id=?", id)
    }

    suspend fun saveCharacter(draft: CharacterDraft) = commit {
        val role = draft.role
        execute("""INSERT INTO library VALUES(?,'Character',?)
            ON CONFLICT(id) DO UPDATE SET title=excluded.title""", role.id, role.title)
        // 编辑只修改可用字段。原始 JSON 始终保留导入时的内容。
        execute("""INSERT INTO character_card VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
            bio=excluded.bio,personality=excluded.personality,scenario=excluded.scenario,examples=excluded.examples,
            openings=excluded.openings,chosen=excluded.chosen,avatar=excluded.avatar,openingIds=excluded.openingIds""",
            role.id, role.bio, role.personality, role.scenario, role.examples, JsonArray(role.openings.map(::JsonPrimitive)).toString(),
            role.defaultOpening, role.avatar ?: byteArrayOf(), role.originalJson.orEmpty(),
            JsonArray(role.openingIds.map(::JsonPrimitive)).toString())
        execute("INSERT OR REPLACE INTO regex_script VALUES(?,?)", role.id, role.scripts.scriptsJson().toString())
        draft.book?.let { book ->
            execute("INSERT INTO library VALUES(?,'Book',?)", book.id, book.title)
            execute("INSERT INTO world_book VALUES(?,?)", book.id, book.originalJson)
        }
        execute("DELETE FROM role_book WHERE role=?", role.id)
        for (book in draft.bookIds) execute("INSERT INTO role_book VALUES(?,?)", role.id, book)
    }

    private fun SQLiteConnection.addItem(item: LibraryItem) =
        execute("INSERT OR IGNORE INTO library VALUES(?,?,?)", item.id, item.kind.name, item.title)

    private fun SQLiteConnection.readBookEdits(data: LibraryData) {
        prepare("SELECT b.id,l.title,b.cover FROM book_edit b JOIN library l ON l.id=b.id").use { row ->
            while (row.step()) {
                val id = row.getText(0)
                val original = data.worldBooks[id]
                val saved = readEntries(id)
                data.worldBooks[id] = WorldBook(id, row.getText(1), original?.restoreMacroKeys(saved) ?: saved,
                    original?.originalJson.orEmpty(), row.getBlob(2).takeIf { it.isNotEmpty() })
            }
        }
    }

    private fun SQLiteConnection.readEntries(id: String): List<WorldEntry> = buildList {
        val rules = prepare("SELECT rules FROM book_rules WHERE book=?").use {
            it.bindText(1, id)
            if (it.step()) Json.parseToJsonElement(it.getText(0)).jsonArray.map { row -> row.jsonObject.entryRules() }
            else emptyList()
        }
        prepare("""SELECT title,body,keywords,constant,enabled,caseSensitive,unsupported,originalRule,
            secondaryKeys,keyCondition,scanDepth,insertionPosition,insertionOrder
            FROM book_entry WHERE book=? ORDER BY position""").use { entry ->
            entry.bindText(1, id)
            while (entry.step()) add(WorldEntry(
                entry.getText(0), entry.getText(1),
                Json.parseToJsonElement(entry.getText(2)).jsonArray.map { it.jsonPrimitive.content },
                entry.getBoolean(3), entry.getBoolean(4), entry.getBoolean(5),
                entry.getText(6).ifEmpty { null }, entry.getText(7).ifEmpty { null },
                Json.parseToJsonElement(entry.getText(8)).jsonArray.map { it.jsonPrimitive.content },
                KeyCondition.valueOf(entry.getText(9)), if (entry.isNull(10)) null else entry.getInt(10),
                BookPosition.valueOf(entry.getText(11)), if (entry.isNull(12)) null else entry.getDouble(12),
                rules.getOrElse(size) { EntryRules() }
            ))
        }
    }

    private fun SQLiteConnection.migrateEditedBooks(version: Int) {
        prepare("SELECT w.id,w.original FROM world_book w JOIN book_edit b ON b.id=w.id").use { row ->
            while (row.step()) {
                val id = row.getText(0)
                val original = readWorldBook(id, "", row.getText(1))
                writeEntries(id, original.upgradeEntries(readEntries(id), version))
            }
        }
    }

    // 编辑版与导入原文分别保存。删除最后一个条目后也保留空书。
    suspend fun saveBook(book: WorldBook, added: Set<String>, removed: Set<String>, global: Boolean) = commit {
        execute("""INSERT INTO library VALUES(?,'Book',?)
            ON CONFLICT(id) DO UPDATE SET title=excluded.title""", book.id, book.title)
        if (book.originalJson.isNotEmpty()) execute("INSERT OR IGNORE INTO world_book VALUES(?,?)", book.id, book.originalJson)
        execute("INSERT OR REPLACE INTO book_edit VALUES(?,?)", book.id, book.cover ?: byteArrayOf())
        writeEntries(book.id, book.entries)
        if (global) execute("INSERT OR IGNORE INTO global_book VALUES(?)", book.id)
        else execute("DELETE FROM global_book WHERE book=?", book.id)
        for (id in removed) execute("DELETE FROM role_book WHERE role=? AND book=?", id, book.id)
        for (id in added) execute("INSERT INTO role_book VALUES(?,?)", id, book.id)
    }

    private fun SQLiteConnection.writeEntries(id: String, entries: List<WorldEntry>) {
        execute("INSERT OR REPLACE INTO book_rules VALUES(?,?)", id, JsonArray(entries.map { it.rules.json() }).toString())
        execute("DELETE FROM book_entry WHERE book=?", id)
        entries.forEachIndexed { index, entry ->
            execute("INSERT INTO book_entry VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, index, entry.title, entry.text,
                JsonArray(entry.keys.map(::JsonPrimitive)).toString(), entry.constant, entry.enabled,
                entry.caseSensitive, entry.unsupported.orEmpty(), entry.originalRule.orEmpty(),
                JsonArray(entry.secondaryKeys.map(::JsonPrimitive)).toString(), entry.condition.name, entry.scanDepth,
                entry.position.name, entry.insertionOrder)
        }
    }

    private fun SQLiteConnection.readProfiles(data: LibraryData) {
        prepare("""SELECT l.id,l.title,p.bio,p.avatar FROM library l
            LEFT JOIN persona p ON p.id=l.id WHERE l.kind='Persona'""").use { row ->
            while (row.step()) {
                val id = row.getText(0)
                data.profiles[id] = if (row.isNull(2)) Persona(id, row.getText(1))
                    else Persona(id, row.getText(1), row.getText(2), row.getBlob(3).takeIf { it.isNotEmpty() })
            }
        }
    }

    suspend fun savePersona(profile: Persona, asDefault: Boolean, bookIds: List<String>) = commit {
        execute("""INSERT INTO library VALUES(?,'Persona',?)
            ON CONFLICT(id) DO UPDATE SET title=excluded.title""", profile.id, profile.name)
        execute("INSERT OR REPLACE INTO persona VALUES(?,?,?)", profile.id, profile.bio, profile.avatar ?: byteArrayOf())
        execute("DELETE FROM persona_book WHERE persona=?", profile.id)
        for (book in bookIds) execute("INSERT INTO persona_book VALUES(?,?)", profile.id, book)
        if (asDefault) execute("INSERT OR REPLACE INTO persona_use VALUES(0,0,0,?)", profile.id)
    }

    fun assignChatBooks(chat: Int, selection: ChatBooks) {
        writes.trySend {
            transaction {
                execute("DELETE FROM chat_book WHERE chat=?", chat)
                val linked = selection.linked.toSet()
                for (id in linked + selection.disabled) {
                    execute("INSERT INTO chat_book VALUES(?,?,?,?)", chat, id, id in linked, id in selection.disabled)
                }
            }
        }
    }

    fun assignPreset(chat: Int, preset: PromptPreset) =
        write("INSERT OR REPLACE INTO preset_use VALUES(?,?)", chat, preset.id)

    // 写入队列按提交顺序执行，连续编辑时只有最后一次落盘才能显示「已保存」。
    private var submittedPreset by mutableIntStateOf(0)
    private var savedPreset by mutableIntStateOf(0)
    val savingPreset get() = submittedPreset != savedPreset

    fun savePreset(preset: PromptPreset, settings: PromptSettings) {
        val revision = ++submittedPreset
        writes.trySend {
            execute("""INSERT INTO prompt_setting(preset,character,persona,examples,books,historyLimit,title,blocks,keepRecent,compression)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(preset) DO UPDATE SET character=excluded.character,persona=excluded.persona,
                examples=excluded.examples,books=excluded.books,historyLimit=excluded.historyLimit,
                title=excluded.title,blocks=excluded.blocks,keepRecent=excluded.keepRecent,compression=excluded.compression""",
                preset.id, settings.character, settings.persona, settings.examples, settings.worldBooks, settings.historyLimit,
                preset.title, settings.chatJson(), settings.keepRecent, settings.compression.json())
            savedPreset = revision
        }
    }

    suspend fun deletePreset(preset: PromptPreset) = commit {
        execute("UPDATE preset_use SET preset=? WHERE preset=?", PromptPreset.Standard.id, preset.id)
        execute("DELETE FROM prompt_setting WHERE preset=?", preset.id)
    }

    fun saveScanDepth(depth: Int) = write("INSERT OR REPLACE INTO preference VALUES('scanDepth',?)", depth)

    fun assignMemoryModel(slot: Int, id: String?) {
        if (id == null) write("DELETE FROM model_use WHERE chat=?", slot)
        else write("INSERT OR REPLACE INTO model_use VALUES(?,?)", slot, id)
    }

    fun assignPersona(use: PersonaUse, id: String) =
        write("INSERT OR REPLACE INTO persona_use VALUES(?,?,?,?)", use.chat, use.branch, use.node, id)

    private fun SQLiteConnection.saveService(service: ChatService) {
        execute("INSERT OR REPLACE INTO service VALUES(?,?,?,?,?,?)", service.id, service.name, service.url,
            encodeServiceKey(service.url, service.key), service.requiresKey, service.protocol.name)
    }

    fun updateService(service: ChatService) {
        writes.trySend { saveService(service) }
    }

    private fun SQLiteConnection.saveThinking(id: String, settings: Thinking) {
        execute("INSERT OR REPLACE INTO model_thinking VALUES(?,?,?,?,?,?,?,?)", id,
            settings.levels.joinToString(",") { it.value }, settings.support != null, settings.support?.default?.value,
            settings.chat?.value, settings.compression?.value, settings.organization?.value, settings.title.value)
    }

    fun updateThinking(id: String, settings: Thinking) {
        writes.trySend { saveThinking(id, settings) }
    }

    fun saveUpdates(settings: UpdatePreferences) {
        write("INSERT OR REPLACE INTO update_settings VALUES(1,?,?,?,?)",
            settings.automatic, settings.prereleases, settings.checkedAt, settings.ignored)
    }

    suspend fun saveCatalog(data: String) = commit {
        execute("INSERT OR REPLACE INTO model_catalog VALUES(1,?)", data)
    }

    fun configureModels(chat: Int?, selectedId: String, setDefault: Boolean, service: ChatService?,
                        models: List<Pair<LibraryItem, ChatModel?>>) {
        writes.trySend {
            transaction {
                if (service != null) saveService(service)
                for ((item, model) in models) {
                    execute("INSERT OR REPLACE INTO library VALUES(?,?,?)", item.id, item.kind.name, item.title)
                    if (model == null) continue
                    execute("INSERT OR REPLACE INTO model_config VALUES(?,?,?,?,?)",
                        model.id, model.serviceId, model.modelId, model.capacity, model.maxOutput)
                    execute("INSERT OR REPLACE INTO model_limits VALUES(?,?,?,?)",
                        model.id, model.maxInput, model.outputLimit, model.estimated)
                    saveThinking(model.id, model.thinking)
                }
                if (chat != null) execute("INSERT OR REPLACE INTO model_use VALUES(?,?)", chat, selectedId)
                if (setDefault) execute("INSERT OR REPLACE INTO model_use VALUES(0,?)", selectedId)
            }
        }
    }

    fun retries(count: Int) = write("INSERT OR REPLACE INTO preference VALUES('retries',?)", count)

    override fun request(chat: Int, snapshot: RequestSnapshot) {
        writes.trySend {
            transaction {
                execute("DELETE FROM request_part WHERE chat=?", chat)
                snapshot.scope?.let {
                    execute("INSERT OR REPLACE INTO request_scope VALUES(?,?,?,?,?)",
                        chat, it.branch, it.preset, it.endpoint, it.model)
                }
                snapshot.parts.forEachIndexed { index, part ->
                    val origins = buildJsonObject {
                        part.origins.forEach { (offset, source) -> put(offset.toString(), source) }
                    }
                    execute("INSERT INTO request_part VALUES(?,?,?,?,?,?,?,?,?,?)",
                        chat, index, snapshot.node, snapshot.sentAt, part.role, part.text, part.source, part.speaker, origins.toString(), part.purpose.name)
                }
            }
        }
    }

    // 需要确认写入结果的操作在事务成功后再更新界面或发布事件。
    private suspend fun commit(block: SQLiteConnection.() -> Unit): Boolean {
        val committed = CompletableDeferred<Boolean>()
        val queued = writes.trySend {
            transaction { block() }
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
                    execute("UPDATE branch SET opening=-1 WHERE chat IN (SELECT id FROM chat WHERE role=?)", item.id)
                    execute("UPDATE chat SET role=? WHERE role=?", replacement.id, item.id)
                }
                execute("DELETE FROM role_book WHERE role=?", item.id)
                execute("DELETE FROM pinned_role WHERE role=?", item.id)
                execute("DELETE FROM regex_script WHERE owner=?", item.id)
                execute("DELETE FROM character_card WHERE id=?", item.id)
            }
            Kind.Persona -> {
                if (replacement != null) execute("UPDATE persona_use SET persona=? WHERE persona=?", replacement.id, item.id)
                execute("UPDATE message SET sender='' WHERE sender=?", item.id)
                execute("DELETE FROM persona_book WHERE persona=?", item.id)
                execute("DELETE FROM persona WHERE id=?", item.id)
            }
            Kind.Book -> {
                execute("DELETE FROM role_book WHERE book=?", item.id)
                execute("DELETE FROM global_book WHERE book=?", item.id)
                execute("DELETE FROM persona_book WHERE book=?", item.id)
                execute("DELETE FROM chat_book WHERE book=?", item.id)
                execute("DELETE FROM world_book WHERE id=?", item.id)
                execute("DELETE FROM book_edit WHERE id=?", item.id)
                execute("DELETE FROM book_rules WHERE book=?", item.id)
                execute("DELETE FROM book_entry WHERE book=?", item.id)
            }
            Kind.Model -> {
                execute("DELETE FROM model_use WHERE model=?", item.id)
                execute("DELETE FROM model_thinking WHERE model=?", item.id)
                execute("DELETE FROM model_limits WHERE model=?", item.id)
                execute("DELETE FROM model_config WHERE id=?", item.id)
                execSQL("DELETE FROM service WHERE id NOT IN (SELECT service FROM model_config)")
            }
        }
        execute("DELETE FROM library WHERE id=?", item.id)
    }

    fun pin(role: Role, pinned: Boolean) {
        if (pinned) write("INSERT INTO pinned_role VALUES(?)", role.id)
        else write("DELETE FROM pinned_role WHERE role=?", role.id)
    }

    override fun rename(chat: Int, title: String) = write("UPDATE chat SET title=? WHERE id=?", title, chat)

    override fun clearPersona(use: PersonaUse) = write(
        "DELETE FROM persona_use WHERE chat=? AND branch=? AND node=?", use.chat, use.branch, use.node
    )

    override suspend fun edit(chat: Int, message: ChatMessage) = commit {
        // 旧扩展仍保存原版本号，正文和版本一起提交后自动失效。
        execute("DELETE FROM web_frame WHERE chat=? AND message=?", chat, message.id)
        execute("UPDATE message SET body=?, revision=? WHERE chat=? AND id=?",
            message.text, message.contentRevision, chat, message.id)
        for ((owner, data) in message.extensions) {
            execute("INSERT OR REPLACE INTO message_extension VALUES(?,?,?,?,?)",
                chat, message.id, owner, data.basedOnRevision, data.payload)
        }
    }

    override suspend fun saveExtension(chat: Int, message: Int, owner: String, data: MessageExtension) = commit {
        execute("""INSERT OR REPLACE INTO message_extension
            SELECT chat,id,?,revision,? FROM message WHERE chat=? AND id=? AND revision=?""",
            owner, data.payload, chat, message, data.basedOnRevision)
    }

    suspend fun deleteChat(id: Int, replacement: Conversation?) = commit {
        for (table in listOf("web_frame", "message_extension", "message", "branch", "persona_use", "model_use", "preset_use",
            "request_part", "request_scope", "chat_book", "chat_summary", "chat_plugin", "plugin_view")) {
            execute("DELETE FROM $table WHERE chat=?", id)
        }
        execute("DELETE FROM chat WHERE id=?", id)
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

    private fun SQLiteConnection.insertChat(chat: Initial) {
        execute("INSERT INTO chat VALUES(?,?,?,?,(SELECT coalesce(max(recent),0)+1 FROM chat),?,0)",
            chat.id, chat.role.id, chat.title, chat.time, chat.active)
        if (chat.persona != null) execute("INSERT INTO persona_use VALUES(?,0,0,?)", chat.id, chat.persona)
        if (chat.model != null) execute("INSERT INTO model_use VALUES(?,?)", chat.id, chat.model)
        execute("INSERT INTO preset_use VALUES(?,?)", chat.id, chat.preset.id)
        for (branch in chat.paths) {
            execute("INSERT INTO branch VALUES(?,?,?,'',0,0,?,0)",
                chat.id, branch.id, branch.messages.lastOrNull()?.id ?: 0, branch.opening)
            for (message in branch.messages) saveMessage(chat.id, message)
        }
    }

    fun insert(chats: List<Conversation>) {
        val rows = chats.map(::initial)
        writes.trySend {
            transaction {
                // 每次插入递增 recent，倒序写入才能让列表首项仍是最近打开的会话。
                for (row in rows.asReversed()) insertChat(row)
            }
        }
    }

    fun open(id: Int, time: String) = write("UPDATE chat SET recent=(SELECT max(recent)+1 FROM chat), time=? WHERE id=?", time, id)
    override fun select(chat: Int, id: Int, node: Int, visited: Long) {
        writes.trySend {
            transaction {
                execute("UPDATE chat SET active=?, node=? WHERE id=?", id, node, chat)
                execute("UPDATE branch SET visited=?,position=? WHERE chat=? AND id=?", visited, node, chat, id)
            }
        }
    }
    fun clearWebFrames() = write("DELETE FROM web_frame")

    suspend fun webFrame(key: WebFrameKey, html: String): ByteArray? {
        val result = CompletableDeferred<ByteArray?>()
        val queued = writes.trySend {
            prepare("SELECT picture FROM web_frame WHERE chat=? AND branch=? AND message=? AND page=? AND revision=? AND html=?").use {
                it.bindInt(1, key.chat)
                it.bindInt(2, key.branch)
                it.bindInt(3, key.message)
                it.bindInt(4, key.index)
                it.bindInt(5, key.revision)
                it.bindText(6, html)
                result.complete(if (it.step()) it.getBlob(0) else null)
            }
        }
        if (queued.isFailure) return null
        return kotlinx.coroutines.selects.select {
            result.onAwait { it }
            writer.onJoin { null }
        }
    }

    private val trimFrames = "DELETE FROM web_frame WHERE rowid IN (SELECT rowid FROM web_frame ORDER BY rowid DESC LIMIT -1 OFFSET ?)"
    fun trimWebFrames(limit: Int) = write(trimFrames, limit)

    fun saveWebFrame(key: WebFrameKey, size: WebFrameSize, html: String, picture: ByteArray, limit: Int) {
        writes.trySend {
            transaction {
                execute("""INSERT OR REPLACE INTO web_frame
                    SELECT chat,?,id,revision,?,?,?,?,?,?,? FROM message
                    WHERE chat=? AND id=? AND revision=? AND NOT EXISTS (SELECT 1 FROM preference WHERE name='webPreview' AND enabled=0)""",
                    key.branch, key.index, size.width, size.height, size.replyHeight, size.layout, html, picture,
                    key.chat, key.message, key.revision)
                execute(trimFrames, limit)
            }
        }
    }

    fun pageHeight(value: IntRange) = write(
        "INSERT OR REPLACE INTO preference VALUES('pageMinHeight',?),('pageMaxHeight',?)", value.first, value.last)
    fun preference(name: String, value: Boolean) = preference(name, if (value) 1 else 0)
    fun preference(name: String, value: Int) = write("INSERT OR REPLACE INTO preference VALUES(?,?)", name, value)
    override fun draft(chat: Int, id: Int, text: String) = write("UPDATE branch SET draft=? WHERE chat=? AND id=?", text, chat, id)

    override fun updateReply(chat: Int, message: ChatMessage) {
        val sql = "UPDATE message SET body=?, interrupted=? WHERE chat=? AND id=?"
        if (message.interrupted || message.extensions.isEmpty()) return write(sql, message.text, message.interrupted, chat, message.id)
        writes.trySend {
            transaction {
                execute(sql, message.text, message.interrupted, chat, message.id)
                for ((owner, value) in message.extensions) {
                    execute("INSERT OR REPLACE INTO message_extension VALUES(?,?,?,?,?)",
                        chat, message.id, owner, value.basedOnRevision, value.payload)
                }
            }
        }
    }

    override fun reject(chat: Int, branch: Branch, user: Int) {
        val parent = branch.messages.lastOrNull()?.id ?: 0
        val draft = branch.draft
        writes.trySend {
            transaction {
                execute("DELETE FROM message WHERE chat=? AND id=?", chat, user)
                execute("UPDATE branch SET tip=?,draft=?,waiting=0 WHERE chat=? AND id=?", parent, draft, chat, branch.id)
            }
        }
    }

    private fun SQLiteConnection.insertSummary(chat: Int, branch: Int, summary: MemorySummary) {
        execute("INSERT INTO chat_summary VALUES(?,?,?,?,?,?,?)", chat, branch, summary.version, summary.at,
            summary.covered, summary.baseVersion, summary.text)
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
        writes.trySend {
            transaction {
                if (message != null) saveMessage(chat, message)
                execute("INSERT OR REPLACE INTO branch VALUES(?,?,?,?,?,?,?,?)",
                    chat, branch.id, tip, draft, waiting, visited, opening, position)
                if (select) execute("UPDATE chat SET active=?, node=0 WHERE id=?", branch.id, chat)
                for (summary in summaries) insertSummary(chat, branch.id, summary)
                for ((id, change) in changes) {
                    execute("INSERT OR IGNORE INTO message_extension VALUES(?,?,?,?,?)",
                        chat, id, owner, change.basedOnRevision, change.payload)
                }
                if (clearDraftOf != null) execute("UPDATE branch SET draft='' WHERE chat=? AND id=?", chat, clearDraftOf)
                for ((use, persona) in inherited) {
                    execute("INSERT INTO persona_use VALUES(?,?,?,?)", chat, branch.id, use.node, persona)
                }
            }
        }
    }

    private fun SQLiteConnection.saveMessage(chat: Int, message: ChatMessage) {
        execute("INSERT OR IGNORE INTO message VALUES(?,?,?,?,?,?,?,?)",
            chat, message.id, message.parentId, message.fromUser, message.text, message.interrupted, message.contentRevision,
            message.senderId.orEmpty())
        for ((owner, value) in message.extensions) {
            execute("INSERT OR IGNORE INTO message_extension VALUES(?,?,?,?,?)",
                chat, message.id, owner, value.basedOnRevision, value.payload)
        }
    }

    private fun write(sql: String, vararg args: Any) {
        writes.trySend { execute(sql, *args) }
    }

    private fun SQLiteConnection.execute(sql: String, vararg args: Any?) {
        prepare(sql).use { statement ->
            args.forEachIndexed { index, value ->
                when (value) {
                    null -> statement.bindNull(index + 1)
                    is ByteArray -> statement.bindBlob(index + 1, value)
                    is Long -> statement.bindLong(index + 1, value)
                    is Int -> statement.bindInt(index + 1, value)
                    is Double -> statement.bindDouble(index + 1, value)
                    is String -> statement.bindText(index + 1, value)
                    is Boolean -> statement.bindBoolean(index + 1, value)
                    else -> error("Unsupported SQL value")
                }
            }
            statement.step()
        }
    }

    private inline fun <T> SQLiteConnection.transaction(block: () -> T): T {
        execSQL("BEGIN")
        try {
            val result = block()
            execSQL("COMMIT")
            return result
        } catch (e: Exception) {
            execSQL("ROLLBACK")
            throw e
        }
    }
}
