package io.github.kineks0_0.luminaweave.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility

// Room 将版本 0 视为空库。仅为已有会话表的早期数据库补齐第一版结构。
internal class ChatDriver : SQLiteDriver {
    private val driver = BundledSQLiteDriver()

    override fun open(fileName: String): SQLiteConnection {
        val db = driver.open(fileName)
        try {
            val version = db.prepare("PRAGMA user_version").use { it.step(); it.getInt(0) }
            if (version == 0 && db.prepare("SELECT 1 FROM sqlite_master WHERE name='chat'").use { it.step() }) {
                db.execSQL("BEGIN IMMEDIATE")
                db.createTables()
                db.upgrade(0)
                db.execSQL("INSERT OR REPLACE INTO preference VALUES('legacyVersion',0)")
                db.execSQL("PRAGMA user_version = 14")
                db.execSQL("COMMIT")
            }
            return db
        } catch (e: Exception) {
            db.close()
            throw e
        }
    }
}

internal fun legacyMigrations() = (1..14).map { version ->
    object : Migration(version, 15) {
        override fun migrate(connection: SQLiteConnection) {
            with(connection) {
                createTables()
                upgrade(version)
                rebuildTables()
                execSQL("INSERT OR IGNORE INTO preference VALUES('legacyVersion',$version)")
            }
        }
    }
}.toTypedArray<Migration>() + object : Migration(15, 16) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE model_thinking ADD COLUMN enabled INTEGER")
    }
} + object : Migration(16, 17) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE message ADD COLUMN sentAt TEXT")
    }
} + object : Migration(17, 18) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE model_config ADD COLUMN tokenizer TEXT")
    }
} + object : Migration(18, 19) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE chat ADD COLUMN status TEXT NOT NULL DEFAULT 'Saved'")
        // 只隐藏各分支均为空或仅有原始开场白的记录。
        connection.execSQL("""UPDATE chat SET status='Hidden'
            WHERE NOT EXISTS (SELECT 1 FROM branch b WHERE b.chat=chat.id AND b.draft<>'')
            AND NOT EXISTS (SELECT 1 FROM message m WHERE m.chat=chat.id AND
                (m.fromUser OR m.parent<>0 OR m.revision<>0 OR NOT EXISTS
                    (SELECT 1 FROM branch b WHERE b.chat=m.chat AND b.tip=m.id AND b.opening>=0)))""")
        connection.execSQL("INSERT OR REPLACE INTO preference VALUES('initialized',1)")
    }
} + object : Migration(19, 20) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE IF NOT EXISTS render_cache (
            chat INTEGER NOT NULL, message INTEGER NOT NULL, stage TEXT NOT NULL,
            signature TEXT NOT NULL, output TEXT NOT NULL, bytes INTEGER NOT NULL, markdown INTEGER, PRIMARY KEY(chat, message, stage))""")
    }
} + object : Migration(20, 21) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE IF NOT EXISTS art_record (
            id TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, owner TEXT NOT NULL,
            image TEXT NOT NULL, payload TEXT NOT NULL)""")
        connection.execSQL("CREATE TABLE IF NOT EXISTS art_image (id TEXT NOT NULL PRIMARY KEY, bytes BLOB NOT NULL)")
    }
} + object : Migration(21, 22) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE IF NOT EXISTS memory_operation (
            chat INTEGER NOT NULL, sequence INTEGER NOT NULL, message INTEGER NOT NULL, revision INTEGER NOT NULL,
            fact TEXT NOT NULL, content TEXT, time INTEGER NOT NULL, PRIMARY KEY(chat, sequence))""")
        connection.execSQL("""CREATE TABLE IF NOT EXISTS native_data (
            chat INTEGER NOT NULL, plugin TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL,
            PRIMARY KEY(chat, plugin, name))""")
    }
} + object : Migration(22, 23) {
    override fun migrate(connection: SQLiteConnection) {
        val exists = connection.prepare("SELECT 1 FROM pragma_table_info('model_config') WHERE name='modalities'").use { it.step() }
        if (!exists) connection.execSQL("ALTER TABLE model_config ADD COLUMN modalities TEXT")
    }
} + object : Migration(23, 24) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE IF NOT EXISTS editor_draft (
            owner TEXT NOT NULL, position INTEGER NOT NULL, value TEXT NOT NULL,
            PRIMARY KEY(owner, position))""")
    }
} + object : Migration(24, 25) {
    override fun migrate(connection: SQLiteConnection) {
        val exists = connection.prepare("SELECT 1 FROM pragma_table_info('chat_summary') WHERE name='stale'").use { it.step() }
        if (!exists) connection.execSQL("ALTER TABLE chat_summary ADD COLUMN stale INTEGER NOT NULL DEFAULT 0")
    }
} + object : Migration(25, 26) {
    override fun migrate(connection: SQLiteConnection) {
        for (table in listOf("chat_summary", "memory_operation")) {
            val exists = connection.prepare("SELECT 1 FROM pragma_table_info('$table') WHERE name='details'").use { it.step() }
            if (!exists) connection.execSQL("ALTER TABLE $table ADD COLUMN details TEXT")
        }
    }
} + object : Migration(26, 27) {
    override fun migrate(connection: SQLiteConnection) {
        for (table in listOf("branch", "memory_operation")) {
            val exists = connection.prepare("SELECT 1 FROM pragma_table_info('$table') WHERE name='memoryVersion'").use { it.step() }
            if (!exists) connection.execSQL("ALTER TABLE $table ADD COLUMN memoryVersion INTEGER NOT NULL DEFAULT 0")
        }
        val previous = connection.prepare("SELECT 1 FROM pragma_table_info('branch') WHERE name='previousMemoryVersion'").use { it.step() }
        if (!previous) connection.execSQL("ALTER TABLE branch ADD COLUMN previousMemoryVersion INTEGER")
    }
} + object : Migration(27, 28) {
    override fun migrate(connection: SQLiteConnection) {
        val exists = connection.prepare("SELECT 1 FROM pragma_table_info('service') WHERE name='balanceRule'").use { it.step() }
        if (!exists) connection.execSQL("ALTER TABLE service ADD COLUMN balanceRule TEXT")
    }
} + object : Migration(28, 29) {
    override fun migrate(connection: SQLiteConnection) {
        val exists = connection.prepare("SELECT 1 FROM pragma_table_info('model_config') WHERE name='generation'").use { it.step() }
        if (!exists) connection.execSQL("ALTER TABLE model_config ADD COLUMN generation TEXT")
    }
}

// 旧表主键和普通列允许 NULL。按 Room 的约束重建，保留按 rowid 排序的资料与缓存顺序。
private fun SQLiteConnection.rebuildTables() {
    rebuild("tavern_scope", """scope TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(scope)""")
    rebuild("plugin_view", """chat INTEGER NOT NULL, plugin TEXT NOT NULL, slot TEXT NOT NULL, PRIMARY KEY(chat)""")
    rebuild("developer_plugin", """id TEXT NOT NULL, manifest TEXT, script TEXT, enabled INTEGER NOT NULL, PRIMARY KEY(id)""")
    rebuild("plugin_setting", """plugin TEXT NOT NULL, defaultEnabled INTEGER NOT NULL, PRIMARY KEY(plugin)""")
    rebuild("chat_plugin", """chat INTEGER NOT NULL, plugin TEXT NOT NULL, enabled INTEGER NOT NULL, PRIMARY KEY(chat, plugin)""")
    rebuild("chat", """id INTEGER NOT NULL, role TEXT NOT NULL, title TEXT NOT NULL, time TEXT NOT NULL, recent INTEGER NOT NULL,
        active INTEGER NOT NULL, node INTEGER NOT NULL, PRIMARY KEY(id)""")
    rebuild("branch", """chat INTEGER NOT NULL, id INTEGER NOT NULL, tip INTEGER NOT NULL, draft TEXT NOT NULL, waiting INTEGER NOT
        NULL, visited INTEGER NOT NULL DEFAULT 0, opening INTEGER NOT NULL DEFAULT -2, position INTEGER NOT
        NULL DEFAULT 0, PRIMARY KEY(chat, id)""")
    rebuild("message", """chat INTEGER NOT NULL, id INTEGER NOT NULL, parent INTEGER NOT NULL, fromUser INTEGER NOT NULL, body TEXT
        NOT NULL, interrupted INTEGER NOT NULL, revision INTEGER NOT NULL DEFAULT 0, sender TEXT, PRIMARY
        KEY(chat, id)""")
    rebuild("web_frame", """chat INTEGER NOT NULL, branch INTEGER NOT NULL, message INTEGER NOT NULL, revision INTEGER NOT NULL, page
        INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, replyHeight INTEGER NOT NULL,
        layout TEXT NOT NULL, html TEXT NOT NULL, picture BLOB NOT NULL, PRIMARY KEY(chat, branch, message,
        page)""")
    rebuild("preference", """name TEXT NOT NULL, enabled INTEGER NOT NULL, PRIMARY KEY(name)""")
    rebuild("library", """id TEXT NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL, PRIMARY KEY(id)""")
    rebuild("character_card", """id TEXT NOT NULL, bio TEXT NOT NULL, personality TEXT NOT NULL, scenario TEXT NOT NULL, examples TEXT NOT
        NULL, openings TEXT NOT NULL, chosen INTEGER NOT NULL, avatar BLOB NOT NULL, original TEXT NOT NULL,
        openingIds TEXT NOT NULL DEFAULT '[]', PRIMARY KEY(id)""")
    rebuild("regex_script", """owner TEXT NOT NULL, scripts TEXT NOT NULL, PRIMARY KEY(owner)""")
    rebuild("book_rules", """book TEXT NOT NULL, rules TEXT NOT NULL, PRIMARY KEY(book)""")
    rebuild("world_book", """id TEXT NOT NULL, original TEXT NOT NULL, PRIMARY KEY(id)""")
    rebuild("book_edit", """id TEXT NOT NULL, cover BLOB NOT NULL, PRIMARY KEY(id)""")
    rebuild("book_entry", """book TEXT NOT NULL, position INTEGER NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, keywords TEXT NOT
        NULL, constant INTEGER NOT NULL, enabled INTEGER NOT NULL, caseSensitive INTEGER NOT NULL,
        unsupported TEXT NOT NULL, originalRule TEXT NOT NULL, secondaryKeys TEXT NOT NULL DEFAULT '[]',
        keyCondition TEXT NOT NULL DEFAULT 'AnyOf', scanDepth INTEGER, insertionPosition TEXT NOT NULL
        DEFAULT 'Default', insertionOrder REAL, PRIMARY KEY(book, position)""")
    rebuild("persona", """id TEXT NOT NULL, bio TEXT NOT NULL, avatar BLOB NOT NULL, PRIMARY KEY(id)""")
    rebuild("preset_use", """chat INTEGER NOT NULL, preset TEXT NOT NULL, PRIMARY KEY(chat)""")
    rebuild("prompt_setting", """preset TEXT NOT NULL, character INTEGER NOT NULL, persona INTEGER NOT NULL, examples INTEGER NOT NULL, books
        INTEGER NOT NULL, depth INTEGER, historyLimit INTEGER NOT NULL, title TEXT, blocks TEXT, keepRecent
        INTEGER NOT NULL DEFAULT 20, compression TEXT, PRIMARY KEY(preset)""")
    rebuild("role_book", """role TEXT NOT NULL, book TEXT NOT NULL, PRIMARY KEY(role, book)""")
    rebuild("persona_use", """chat INTEGER NOT NULL, branch INTEGER NOT NULL, node INTEGER NOT NULL, persona TEXT NOT NULL, PRIMARY
        KEY(chat, branch, node)""")
    rebuild("model_use", """chat INTEGER NOT NULL, model TEXT NOT NULL, PRIMARY KEY(chat)""")
    rebuild("service", """id TEXT NOT NULL, name TEXT NOT NULL, url TEXT NOT NULL, credential BLOB NOT NULL, requiresKey INTEGER NOT
        NULL, protocol TEXT NOT NULL DEFAULT 'ChatCompletions', PRIMARY KEY(id)""")
    rebuild("model_config", """id TEXT NOT NULL, service TEXT NOT NULL, model TEXT NOT NULL, capacity INTEGER NOT NULL, maxOutput INTEGER
        NOT NULL, PRIMARY KEY(id)""")
    rebuild("model_limits", """model TEXT NOT NULL, maxInput INTEGER, outputLimit INTEGER, estimated INTEGER NOT NULL, PRIMARY KEY(model)""")
    rebuild("update_settings", """id INTEGER NOT NULL, automatic INTEGER NOT NULL, prereleases INTEGER NOT NULL, checkedAt INTEGER NOT NULL,
        ignored TEXT NOT NULL, PRIMARY KEY(id)""")
    rebuild("model_catalog", """id INTEGER NOT NULL, data TEXT NOT NULL, PRIMARY KEY(id)""")
    rebuild("model_thinking", """model TEXT NOT NULL, levels TEXT NOT NULL, detected INTEGER NOT NULL, defaultLevel TEXT, chat TEXT,
        compression TEXT, organization TEXT, title TEXT NOT NULL, PRIMARY KEY(model)""")
    rebuild("request_part", """chat INTEGER NOT NULL, position INTEGER NOT NULL, node INTEGER NOT NULL, sentAt INTEGER NOT NULL, role TEXT
        NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, speaker TEXT NOT NULL DEFAULT '', origins TEXT
        NOT NULL DEFAULT '{}', purpose TEXT NOT NULL DEFAULT 'Fixed', PRIMARY KEY(chat, position)""")
    rebuild("pinned_role", """role TEXT NOT NULL, PRIMARY KEY(role)""")
    rebuild("message_extension", """chat INTEGER NOT NULL, message INTEGER NOT NULL, owner TEXT NOT NULL, revision INTEGER NOT NULL, payload
        TEXT NOT NULL, PRIMARY KEY(chat, message, owner)""")
    rebuild("global_book", """book TEXT NOT NULL, PRIMARY KEY(book)""")
    rebuild("persona_book", """persona TEXT NOT NULL, book TEXT NOT NULL, PRIMARY KEY(persona, book)""")
    rebuild("chat_book", """chat INTEGER NOT NULL, book TEXT NOT NULL, linked INTEGER NOT NULL, disabled INTEGER NOT NULL, PRIMARY
        KEY(chat, book)""")
    rebuild("chat_summary", """chat INTEGER NOT NULL, branch INTEGER NOT NULL, version INTEGER NOT NULL, atCount INTEGER NOT NULL, covered
        INTEGER NOT NULL, baseVersion INTEGER, body TEXT NOT NULL, PRIMARY KEY(chat, branch, version)""")
    rebuild("request_scope", """chat INTEGER NOT NULL, branch INTEGER NOT NULL, preset TEXT NOT NULL, endpoint TEXT NOT NULL, model TEXT NOT
        NULL, PRIMARY KEY(chat)""")
    execSQL("CREATE UNIQUE INDEX index_model_config_service_model ON model_config(service, model)")
}

private fun SQLiteConnection.rebuild(table: String, columns: String) {
    execSQL("CREATE TABLE new_$table ($columns)")
    // 同一旧版本可能包含已移除的列，按目标表的列名和顺序读取。
    val fields = prepare("PRAGMA table_info(new_$table)").use { rows ->
        buildList { while (rows.step()) add(rows.getText(1)) }.joinToString(", ")
    }
    execSQL("INSERT INTO new_$table ($fields) SELECT $fields FROM $table ORDER BY rowid")
    execSQL("DROP TABLE $table")
    execSQL("ALTER TABLE new_$table RENAME TO $table")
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
    }
    if (version < 2) {
        execSQL("ALTER TABLE branch ADD COLUMN opening INTEGER NOT NULL DEFAULT -2")
        execSQL("ALTER TABLE branch ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
        execSQL("""UPDATE branch SET position=chat.node FROM chat
            WHERE chat.id=branch.chat AND chat.active=branch.id""")
    }
    if (version < 3) {
        execSQL("ALTER TABLE request_part ADD COLUMN speaker TEXT NOT NULL DEFAULT ''")
        execSQL("ALTER TABLE request_part ADD COLUMN origins TEXT NOT NULL DEFAULT '{}'")
    }
    if (version < 4) {
        execSQL("ALTER TABLE character_card ADD COLUMN openingIds TEXT NOT NULL DEFAULT '[]'")
        execSQL("ALTER TABLE message ADD COLUMN sender TEXT")
    }
    if (version < 5) {
        // 旧库的角色关联保持原样，其他来源由用户首次启用时写入。
        execSQL("CREATE TABLE IF NOT EXISTS global_book(book TEXT PRIMARY KEY)")
        execSQL("CREATE TABLE IF NOT EXISTS persona_book(persona TEXT, book TEXT, PRIMARY KEY(persona,book))")
        execSQL("""CREATE TABLE IF NOT EXISTS chat_book(chat INTEGER, book TEXT, linked INTEGER,
            disabled INTEGER, PRIMARY KEY(chat,book))""")
    }
    if (version < 6) {
        execSQL("ALTER TABLE book_entry ADD COLUMN secondaryKeys TEXT NOT NULL DEFAULT '[]'")
        execSQL("ALTER TABLE book_entry ADD COLUMN keyCondition TEXT NOT NULL DEFAULT 'AnyOf'")
        execSQL("ALTER TABLE book_entry ADD COLUMN scanDepth INTEGER")
    }
    if (version < 7) {
        execSQL("ALTER TABLE book_entry ADD COLUMN insertionPosition TEXT NOT NULL DEFAULT 'Default'")
        execSQL("ALTER TABLE book_entry ADD COLUMN insertionOrder REAL")
    }
    if (version < 8) {
        execSQL("ALTER TABLE prompt_setting ADD COLUMN title TEXT")
        execSQL("ALTER TABLE prompt_setting ADD COLUMN blocks TEXT")
    }
    if (version < 9) {
        execSQL("ALTER TABLE prompt_setting ADD COLUMN keepRecent INTEGER NOT NULL DEFAULT 20")
        execSQL("""CREATE TABLE IF NOT EXISTS chat_summary(chat INTEGER, branch INTEGER, version INTEGER,
            atCount INTEGER, covered INTEGER, baseVersion INTEGER, body TEXT, PRIMARY KEY(chat,branch,version))""")
    }
    if (version < 10) {
        execSQL("ALTER TABLE prompt_setting ADD COLUMN compression TEXT")
        execSQL("""CREATE TABLE IF NOT EXISTS request_scope(chat INTEGER PRIMARY KEY, branch INTEGER,
            preset TEXT, endpoint TEXT, model TEXT)""")
    }
    if (version < 11) {
        execSQL("ALTER TABLE service ADD COLUMN protocol TEXT NOT NULL DEFAULT 'ChatCompletions'")
        execSQL("UPDATE request_scope SET endpoint = endpoint || '/chat/completions'")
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
    }
    if (version < 14) {
        // 任一旧会话启用过酒馆兼容，升级后全局启用。其他插件仍按会话设置。
        prepare("""INSERT OR IGNORE INTO preference(name, enabled)
            SELECT 'tavernEnabled', MAX(enabled) FROM chat_plugin WHERE plugin=? GROUP BY plugin""").use {
            it.bindText(1, TavernCompatibility.id)
            it.step()
        }
        prepare("DELETE FROM chat_plugin WHERE plugin=?").use {
            it.bindText(1, TavernCompatibility.id)
            it.step()
        }
    }
}
