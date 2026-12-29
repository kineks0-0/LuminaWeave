package io.github.kineks0_0.luminaweave.data.local.backup

import androidx.room.Transactor
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteStatement
import io.github.kineks0_0.luminaweave.data.local.art.*
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.data.local.library.*
import io.github.kineks0_0.luminaweave.data.local.plugin.readBuiltInPlugins
import io.github.kineks0_0.luminaweave.data.local.preset.chatJson
import io.github.kineks0_0.luminaweave.data.local.preset.json
import io.github.kineks0_0.luminaweave.data.local.preset.readPresets
import io.github.kineks0_0.luminaweave.StartupTimer
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.library.WallpaperStyle
import io.github.kineks0_0.luminaweave.domain.plugin.ArtPluginId
import io.github.kineks0_0.luminaweave.domain.llm.BalanceRule
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.serviceUrl
import io.github.kineks0_0.luminaweave.platform.decodeServiceKey
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey
import java.io.*
import java.util.zip.*
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal enum class BackupGroup(val label: String, vararg val tables: String) {
    Preferences("应用设置", "preference", "update_settings"),
    Chats("聊天记录与分支", "chat", "branch", "message", "message_extension", "chat_summary",
        "request_scope", "request_part", "chat_book", "persona_use", "model_use", "preset_use", "chat_plugin", "plugin_view", "memory_operation", "native_data"),
    Characters("角色卡与头像", "library", "character_card", "regex_script", "pinned_role", "editor_draft"),
    Personas("用户身份", "library", "persona", "persona_use"),
    Books("世界书与关联", "library", "world_book", "book_edit", "book_entry", "book_rules", "global_book", "role_book", "persona_book", "editor_draft"),
    Presets("提示词预设", "prompt_setting", "preset_use"),
    Models("模型服务与模型", "library", "model_config", "service", "model_limits", "model_thinking", "model_use"),
    Scripts("全局正则与酒馆变量", "regex_script", "tavern_scope"),
    Plugins("插件", "developer_plugin", "plugin_setting", "plugin_view", "native_data");

    val kind get() = when (this) {
        Characters -> Kind.Character
        Personas -> Kind.Persona
        Books -> Kind.Book
        Models -> Kind.Model
        else -> null
    }
}

private const val Header = "LuminaWeave-v1"
private val bindings = setOf("persona_use", "model_use", "preset_use", "plugin_view", "native_data")
private val optionalTables = setOf("memory_operation", "native_data", "editor_draft")
private val blobs = setOf("avatar", "cover")
// 上次请求可能包含未选中的世界书、身份和预设正文。
private val backupOnly = setOf("pinned_role", "editor_draft", "global_book", "role_book", "persona_book",
    "request_scope", "request_part")

private fun BackupGroup.localOnly(table: String) = table in backupOnly || this != BackupGroup.Chats && table in bindings

internal class DataBackup(val open: () -> InputStream) {
    val options = ZipInputStream(open()).use { it.header() }
    val groups get() = options.keys
    var missingLinks: Set<Kind> = emptySet()
        private set
    var missingPreset = false
        private set

    suspend fun restore(
        store: ChatStore, selected: BackupSelection, singleChat: Boolean = false
    ): Pair<ChatStore.Display, ChatStore.Saved>? {
        if (singleChat) selected.checkSingleChat()
        require(selected.isNotEmpty() && selected.all { (group, items) ->
            items.isNotEmpty() && options.getValue(group).keys.containsAll(items.keys)
        })
        val removed = mutableSetOf<Kind>()
        var unavailablePreset = false
        return store.writer.awaitResult {
            useWriterConnection { db ->
                db.immediateTransaction {
                    val merge = BackupMerge(db, selected, library().libraryItems(), models().services(), singleChat)
                    val localPresets = if (singleChat && BackupGroup.Presets in selected) {
                        LibraryData().also { presets().readPresets(it) }
                    } else null
                    ZipInputStream(open().buffered()).use { zip ->
                        require(zip.header() == options)
                        var entry = zip.nextEntry
                        for ((group, table) in groups.sections()) {
                            val section = "${group.name}/$table"
                            if (table == "editor_draft" && group == BackupGroup.Books && group in selected &&
                                (singleChat || entry?.name != section)) {
                                library().detachBookDrafts(merge.books)
                            }
                            if (entry?.name != section && table in optionalTables) continue
                            require(entry?.name == section)
                            val included = group in selected || group == BackupGroup.Characters && BackupGroup.Chats in selected
                            if (included && !(singleChat && group.localOnly(table))) {
                                merge.read(group, table, zip.bufferedReader())
                            }
                            entry = zip.nextEntry
                        }
                        if (entry?.name == "art/records") merge.readArt(art(), zip)
                    }
                    merge.finish(removed)
                    val prefs = settings().preferences().associate { it.name to it.enabled }
                    val saved = restore(readBuiltInPlugins(), prefs, StartupTimer(), importing = true)
                    if (singleChat) {
                        val id = merge.chats.values.single()
                        val preset = saved.library.presetIds[id]
                        unavailablePreset = preset != null && saved.library.presets.none { it.id == preset }
                    }
                    if (localPresets != null) {
                        for (preset in saved.library.presets) {
                            if (preset.id !in selected.getValue(BackupGroup.Presets)) continue
                            val settings = saved.library.settingsFor(preset)
                            val drafts = localPresets.settings[preset.id]?.value?.drafts.orEmpty()
                            if (settings.drafts == drafts) continue
                            val merged = settings.copy(drafts = drafts)
                            presets().savePrompt(preset.id, merged.character, merged.persona, merged.examples, merged.worldBooks,
                                merged.historyLimit, preset.title, merged.chatJson(), merged.keepRecent, merged.compression.json())
                            saved.library.settings[preset.id] = lazyOf(merged)
                        }
                    }
                    // 导入时在事务内解析，损坏的预设或角色卡随整次导入回滚。
                    saved.library.settings.values.forEach { it.value }
                    saved.library.roles.forEach { role ->
                        role.openings.size
                        role.scripts.size
                    }
                    require(saved.chats.all { chat -> chat.paths.any { it.id == chat.selectedBranchId } })
                    ChatStore.Display(prefs) to saved
                }
            }
        }?.also {
            missingLinks = removed
            missingPreset = unavailablePreset
        }
    }
}

private fun ZipInputStream.header(): BackupSelection {
    require(nextEntry?.name == Header)
    return Json.parseToJsonElement(bufferedReader().readLine()).jsonObject.entries.associate { (name, items) ->
        BackupGroup.valueOf(name) to items.jsonObject.mapValues { it.value.jsonPrimitive.content }
    }.also { require(it.isNotEmpty() && it.values.none { items -> items.isEmpty() }) }
}

// 仅备份会话时也带上会话引用的角色，恢复时只补缺失的角色。
private fun Set<BackupGroup>.sections() = sequence {
    for (group in BackupGroup.entries) {
        if (group in this@sections || group == BackupGroup.Characters && BackupGroup.Chats in this@sections) {
            for (table in group.tables) yield(group to table)
        }
    }
}

internal suspend fun ChatStore.exportBackup(
    selection: BackupSelection, output: OutputStream, includeKeys: Boolean, singleChat: Boolean = false
): Boolean {
    if (singleChat) selection.checkSingleChat()
    val groups = selection.keys
    val filterRows = BackupFilter(selection)
    require(groups.isNotEmpty())
    return writer.awaitResult {
        useWriterConnection { db ->
            ZipOutputStream(output.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(Header))
                val header = buildJsonObject {
                    for ((group, items) in selection) putJsonObject(group.name) {
                        items.forEach { (id, title) -> put(id, title) }
                    }
                }
                zip.write(header.toString().encodeToByteArray())
                val writer = zip.bufferedWriter()
                for ((group, table) in groups.sections()) {
                    // 空草稿分区表示清空，本会话包不包含资料草稿。
                    if (singleChat && table == "editor_draft") continue
                    zip.putNextEntry(ZipEntry("${group.name}/$table"))
                    if (singleChat && group.localOnly(table)) continue
                    val filter = when {
                        table == "library" -> "kind='${group.kind!!.name}'"
                        table == "regex_script" -> if (group == BackupGroup.Scripts) "owner=''" else "owner<>''"
                        table in bindings -> if (group == BackupGroup.Chats) "chat>0" else "chat<=0"
                        table == "preference" -> "name NOT IN ('legacyVersion','initialized','choosingRole') AND name NOT LIKE '$CardPermission%' AND name NOT LIKE '$PresetPermission%'"
                        else -> "1"
                    }
                    db.usePrepared("SELECT * FROM $table WHERE $filter ORDER BY rowid") { rows ->
                        val columns = rows.columns()
                        while (rows.step()) {
                            if (!filterRows.includes(group, table) { rows.getText(columns.indexOf(it)) }) continue
                            val row = buildJsonObject {
                                for ((i, key) in columns.withIndex()) {
                                    if (key == "credential") {
                                        if (includeKeys) {
                                            val url = rows.getText(columns.indexOf("url"))
                                            val value = decodeServiceKey(url, rows.getBlob(i))
                                            if (value.isNotBlank()) put("apiKey", value)
                                        }
                                        continue
                                    }
                                    put(key, when {
                                        rows.isNull(i) -> JsonNull
                                        singleChat && table == "prompt_setting" && key == "blocks" -> {
                                            val blocks = Json.parseToJsonElement(rows.getText(i))
                                            JsonPrimitive(if (blocks is JsonObject) JsonObject(blocks - "drafts").toString() else rows.getText(i))
                                        }
                                        key in blobs -> JsonPrimitive(Base64.encode(rows.getBlob(i)))
                                        else -> JsonPrimitive(rows.getText(i))
                                    })
                                }
                            }
                            writer.write(row.toString())
                            writer.newLine()
                        }
                    }
                    writer.flush()
                }
                zip.writeArt(art(), filterRows)
            }
        }
        true
    } == true
}

private fun SQLiteStatement.columns() = List(getColumnCount()) { getColumnName(it) }
private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

// 放在原有分组之后，旧备份仍用原来的分组顺序读取。多条记录共用的图片只写入一次。
private suspend fun ZipOutputStream.writeArt(dao: ArtDao, filter: BackupFilter) {
    // 旧版备份没有画风库标记，恢复时保留本地预设。新版空库也写出标记。
    val records = (listOf(ArtRecord("style", "style", "")) + dao.records()).filter { filter.includesArt(it) }
    // 空分区表示明确备份了空配置，旧备份没有此分区。
    putNextEntry(ZipEntry("art/records"))
    val writer = bufferedWriter()
    for (row in records) {
        writer.write(buildJsonObject {
            put("id", row.id)
            put("kind", row.kind)
            put("owner", row.owner)
            put("image", row.image)
            put("payload", row.payload)
        }.toString())
        writer.newLine()
    }
    writer.flush()
    for (image in records.map { it.image }.distinct()) {
        if (image.isEmpty()) continue
        putNextEntry(ZipEntry("art/images/$image"))
        write(checkNotNull(dao.image(image)))
    }
}

private fun ArtRecord.validateArt() {
    val field = id.removePrefix("$kind:$owner:")
    when {
        field == "wall" -> WallpaperStyle.read(payload)
        field.startsWith("art:") -> {
            val item = Json.parseToJsonElement(payload).jsonObject
            require(item.text("message").toIntOrNull() != null)
            require(item.text("revision").toIntOrNull() != null)
            require(item.text("prompt").isNotBlank())
            require(item.values.all { it is JsonPrimitive })
        }
        kind == "groups" -> for (entry in Json.parseToJsonElement(payload).jsonArray) {
            val group = entry.jsonObject
            require(group.text("count").toInt() > 0 && group.text("interval").toInt() >= 0)
            require(group.values.all { it is JsonPrimitive })
        }
    }
}

private class BackupMerge(
    val db: Transactor, val selected: BackupSelection, items: List<LibraryRow>, services: List<ServiceRow>,
    private val singleChat: Boolean
) {
    val filter = BackupFilter(selected)
    val kinds = items.associate { it.id to it.kind }.toMutableMap()
    val keys = services.associateBy { it.id }
    val missing = mutableSetOf<String>()
    val books = mutableSetOf<String>()
    val chats = mutableMapOf<Int, Int>()
    var lastId = 0
    var previousMax = 0

    suspend fun readArt(dao: ArtDao, zip: ZipInputStream) {
        val images = mutableMapOf<String, String>()
        for (id in selected[BackupGroup.Characters].orEmpty().keys) dao.deleteRecords("role", id)
        if (ArtPluginId in selected[BackupGroup.Plugins].orEmpty()) dao.remove("groups")
        val references = mutableMapOf<String, Int>()
        val pictures = mutableMapOf<String, MutableSet<Int>>()
        val styles = mutableSetOf<String>()
        val samples = mutableSetOf<String>()
        for (line in zip.bufferedReader().lineSequence()) {
            val fields = Json.parseToJsonElement(line).jsonObject
            val row = ArtRecord(fields.text("id"), fields.text("kind"), fields.text("owner"),
                fields.text("image"), fields.text("payload"))
            if (!filter.includesArt(row, missing)) continue
            val record = when (row.kind) {
                "style" -> {
                    if (row.id == "style") {
                        db.usePrepared("DELETE FROM art_record WHERE kind='style'") { it.step() }
                        continue
                    }
                    require(row.owner.isNotBlank() && ':' !in row.owner)
                    if (row.id == "style:${row.owner}") {
                        val preset = Json.parseToJsonElement(row.payload).jsonObject
                        require(row.image.isEmpty() && preset.text("name").isNotBlank() && preset.getValue("text").jsonPrimitive.isString)
                        styles.add(row.owner)
                    } else {
                        val index = row.id.substringAfterLast(':').toInt()
                        require(index >= 0 && row.id == "style:${row.owner}:ref:$index" && row.image.isNotEmpty())
                        samples.add(row.owner)
                    }
                    row
                }
                "chat" -> {
                    val owner = chats.getValue(row.owner.toInt()).toString()
                    val prefix = "chat:${row.owner}:"
                    require(row.id.startsWith(prefix))
                    row.copy(id = "chat:$owner:${row.id.removePrefix(prefix)}", owner = owner)
                }
                "role" -> {
                    require(row.id.startsWith("role:${row.owner}:"))
                    val field = row.id.removePrefix("role:${row.owner}:")
                    if (field == "refs") {
                        references[row.owner] = row.payload.substringBefore(':').toInt()
                        require(row.payload.substringAfter(':').toBooleanStrictOrNull() != null)
                    } else if (field.startsWith("ref:")) {
                        val index = field.removePrefix("ref:").toInt()
                        require(field == "ref:$index" && row.image.isNotEmpty())
                        pictures.getOrPut(row.owner) { mutableSetOf() }.add(index)
                    }
                    row
                }
                else -> {
                    require(row.id == row.kind && row.owner.isEmpty())
                    if (row.kind == "service" && dao.record("service").serviceUrl() != row.serviceUrl()) dao.remove("key")
                    row
                }
            }
            record.validateArt()
            val image = if (row.image.isEmpty()) "" else images.getOrPut(row.image) { Uuid.random().toString() }
            dao.put(record.copy(image = image))
        }
        require(styles.containsAll(samples))
        for (owner in references.keys + pictures.keys) {
            val count = references.getValue(owner)
            val indices = pictures[owner].orEmpty()
            require(indices.size == count && indices.all { it in 0 until count })
        }
        while (images.isNotEmpty()) {
            val entry = requireNotNull(zip.nextEntry)
            val id = images.remove(entry.name.removePrefix("art/images/")) ?: continue
            dao.putImage(ArtImageRow(id, zip.readBytes()))
        }
        dao.clearUnusedImages()
    }

    suspend fun read(group: BackupGroup, table: String, input: BufferedReader) {
        if (table == "chat") {
            previousMax = db.usePrepared("SELECT coalesce(max(id),0) FROM chat") { it.step(); it.getInt(0) }
            lastId = previousMax
        }
        // 未写入过的偏好代表默认值，恢复时也要生效。
        if (table == "preference") {
            val names = db.usePrepared("SELECT name FROM preference") { rows ->
                buildList { while (rows.step()) add(rows.getText(0)) }
            }
            db.usePrepared("DELETE FROM preference WHERE name=?") { stmt ->
                for (name in names) if (!name.isScriptPermission() && name != "initialized" && name != "choosingRole" && preferenceModule(name) in selected.getValue(group)) {
                    stmt.bindText(1, name)
                    stmt.step()
                    stmt.reset()
                }
            }
        }
        if (table == "update_settings" && "updates" in selected.getValue(group)) {
            db.usePrepared("DELETE FROM update_settings") { it.step() }
        }
        val cleanup = when (table) {
            "book_edit" -> "DELETE FROM book_edit WHERE id=?"
            "book_entry" -> "DELETE FROM book_entry WHERE book=?"
            "editor_draft" -> "DELETE FROM editor_draft WHERE owner=?"
            // 内置角色和预设默认没有配置行，覆盖时不能沿用本地改动。
            "character_card", "world_book", "persona" -> if (singleChat) "DELETE FROM $table WHERE id=?" else null
            "regex_script" -> if (singleChat) "DELETE FROM regex_script WHERE owner=?" else null
            "prompt_setting" -> if (singleChat) "DELETE FROM prompt_setting WHERE preset=?" else null
            "book_rules" -> if (singleChat) "DELETE FROM book_rules WHERE book=?" else null
            else -> null
        }
        if (cleanup != null) db.usePrepared(cleanup) { stmt ->
            val owners = if (group == BackupGroup.Books) books else selected[group].orEmpty().keys
            for (id in owners) {
                stmt.bindText(1, id)
                stmt.step()
                stmt.reset()
            }
        }
        val columns = db.usePrepared("SELECT * FROM $table LIMIT 0") { it.columns() }
        val replacedPermissions = mutableListOf<String>()
        val mode = if (group == BackupGroup.Chats) "INSERT" else "INSERT OR REPLACE"
        db.usePrepared("$mode INTO $table VALUES (${columns.joinToString { "?" }})") { stmt ->
            for (line in input.lineSequence()) {
                val row = Json.parseToJsonElement(line).jsonObject
                if (!filter.includes(group, table, missing, row::text)) continue
                when (table) {
                    "library" -> {
                        val id = row.text("id")
                        val kind = requireNotNull(group.kind).name
                        require(row.text("kind") == kind && (kinds[id] ?: kind) == kind)
                        kinds[id] = kind
                        if (group == BackupGroup.Books) books.add(id)
                    }
                    "chat" -> {
                        val role = row.text("role")
                        if (role !in kinds) missing.add(role)
                        val id = row.text("id").toInt()
                        require(id > 0 && chats.put(id, ++lastId) == null)
                    }
                    "character_card" -> replacedPermissions.add(CardPermission + row.text("id"))
                    "prompt_setting" -> replacedPermissions.add(PresetPermission + row.text("preset"))
                    "preference" -> {
                        if (row.text("name").isScriptPermission()) continue
                        require(row.text("name") != "legacyVersion")
                        val value = row.text("enabled").toInt()
                        if (row.text("name") == "tokenUnit") require(value in TokenUnit.entries.indices)
                    }
                    "role_book" -> if (kinds[row.text("role")] != Kind.Character.name) continue
                    "persona_book" -> if (kinds[row.text("persona")] != Kind.Persona.name) continue
                    "service" -> {
                        require(serviceUrl(row.text("url")) != null)
                        BalanceRule.decode(row["balanceRule"]?.jsonPrimitive?.contentOrNull)
                    }
                    "regex_script" -> require((row.text("owner") == "") == (group == BackupGroup.Scripts))
                    "message" -> require(row.text("parent").toInt() in 0 until row.text("id").toInt())
                }
                for ((i, key) in columns.withIndex()) {
                    val index = i + 1
                    when {
                        table == "chat" && key == "status" && (singleChat || key !in row) -> stmt.bindText(index, "Saved")
                        (table == "branch" || table == "memory_operation") && key == "memoryVersion" && key !in row ->
                            stmt.bindInt(index, 0)
                        table == "branch" && key == "previousMemoryVersion" && key !in row -> stmt.bindNull(index)
                        table == "chat_summary" && key == "stale" && key !in row -> stmt.bindInt(index, 0)
                        (table == "chat_summary" || table == "memory_operation") && key == "details" && key !in row ->
                            stmt.bindNull(index)
                        table == "service" && key == "balanceRule" && key !in row -> stmt.bindNull(index)
                        key == "credential" -> {
                            val service = keys[row.text("id")]?.takeIf { it.url == row.text("url") }
                            val local = service?.credential
                            val credential = if (local != null && local.isNotEmpty()) local else {
                                encodeServiceKey(row.text("url"), row["apiKey"]?.jsonPrimitive?.contentOrNull.orEmpty())
                            }
                            stmt.bindBlob(index, credential)
                        }
                        group == BackupGroup.Chats && (key == "chat" || table == "chat" && key == "id") ->
                            stmt.bindInt(index, chats.getValue(row.text(key).toInt()))
                        key == "chat" && table in bindings -> {
                            val slot = row.text(key).toInt()
                            require(slot == 0 || table == "model_use" && (slot in -4..-1 || TaskModel.from(slot) != null))
                            stmt.bindInt(index, slot)
                        }
                        table == "model_config" && key in setOf("tokenizer", "modalities", "generation") && key !in row -> stmt.bindNull(index)
                        row.getValue(key) == JsonNull -> stmt.bindNull(index)
                        key in blobs -> stmt.bindBlob(index, Base64.decode(row.text(key)))
                        else -> stmt.bindText(index, row.text(key))
                    }
                }
                stmt.step()
                stmt.reset()
            }
        }
        if (replacedPermissions.isNotEmpty()) db.usePrepared("DELETE FROM preference WHERE name=?") { clear ->
            for (id in replacedPermissions) {
                clear.bindText(1, id)
                clear.step()
                clear.reset()
            }
        }
    }

    suspend fun finish(removed: MutableSet<Kind>) {
        require(missing.all { kinds[it] == Kind.Character.name })
        if (chats.isEmpty()) return
        // 同角色优先保留有内容的本地草稿，冲突的文本仍可从会话列表找回。
        if (!singleChat) db.usePrepared("""WITH drafts AS (
            SELECT c.id, EXISTS(SELECT 1 FROM branch b WHERE b.chat=c.id AND b.draft<>'') AS written,
                c.role FROM chat c WHERE c.status='Draft'
        ), ranked AS (
            SELECT id, written, row_number() OVER (PARTITION BY role ORDER BY written DESC, id) AS position
            FROM drafts
        )
        UPDATE chat SET status=CASE WHEN ranked.written THEN 'Saved' ELSE 'Hidden' END
        FROM ranked WHERE chat.id=ranked.id AND ranked.position>1""") { it.step() }
        // 聊天可单独导入，未随备份恢复的模型、身份和世界书不能留下失效绑定。
        for ((table, key, kind) in listOf(
            Triple("model_use", "model", Kind.Model),
            Triple("persona_use", "persona", Kind.Persona),
            Triple("chat_book", "book", Kind.Book)
        )) {
            db.usePrepared("DELETE FROM $table WHERE chat>? AND $key NOT IN (SELECT id FROM library WHERE kind=?)") {
                it.bindInt(1, previousMax)
                it.bindText(2, kind.name)
                it.step()
            }
            if (singleChat) db.usePrepared("SELECT changes()") {
                if (it.step() && it.getInt(0) > 0) removed.add(kind)
            }
        }
    }
}
