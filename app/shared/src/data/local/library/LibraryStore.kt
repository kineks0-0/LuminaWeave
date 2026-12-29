package io.github.kineks0_0.luminaweave.data.local.library

import io.github.kineks0_0.luminaweave.data.local.art.removeOwner
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.data.local.exchange.*
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.character.RoleText
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.regex.*
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryRules
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryDrafts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future

// 资料可能在酒馆快照计算中首次加载，等待数据库时不能重入当前线程的会话监听。
private fun <T> readStored(read: suspend () -> T) = CoroutineScope(Dispatchers.IO).future { read() }.get()

private fun <T> stored(read: suspend () -> T) = lazy { readStored(read) }

internal suspend fun LibraryDao.readLibrary(seed: Boolean, eagerCards: Boolean, currentRole: String?): LibraryData {
    val data = LibraryData()
    for ((id, rows) in drafts().groupBy { it.owner }) {
        data.drafts[id] = LibraryDrafts(rows.find { it.position == -1 }?.value,
            rows.filter { it.position >= 0 }.associate { it.position to decodeEntryDraft(it.value) })
    }
    for (row in libraryItems()) data.items.add(LibraryItem(row.id, Kind.valueOf(row.kind), row.title))
    if (seed && data.items.isEmpty()) {
        data.seed()
        data.items.forEach { addItem(it) }
    } else {
        readCards(data, eagerCards, currentRole)
        readProfiles(data)
        readBooks(data)
        readBookLinks(data)
        for (row in roleBooks()) data.books.add(data.role(row.role) to row.book)
        for (row in pinnedRoles()) data.pinned.add(data.role(row.role))
    }
    for (row in personas()) data.personas[PersonaUse(row.chat, row.branch, row.node)] = row.persona
    data.globalScripts = scripts("")?.let { Json.parseToJsonElement(it).scripts() }.orEmpty()
    return data
}

internal suspend fun LibraryDao.migrateBooks(version: Int) {
    for (book in legacyBooks()) {
        val original = readWorldBook(book.id, "", book.original)
        writeEntries(book.id, original.upgradeEntries(decodeEntries(entries(book.id), rules(book.id)), version))
    }
}

private suspend fun LibraryDao.readBookLinks(data: LibraryData) {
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

private suspend fun LibraryDao.readCards(data: LibraryData, eager: Boolean, currentRole: String?) {
    for (row in cards()) {
        val id = row.id
        if (id == Role.Assistant.id && !row.hasCard) {
            val raw = scripts(id)
            val role = Role.Assistant
            data.roles.add(if (raw == null) role else role.copy(scripts = StoredList { Json.parseToJsonElement(raw).scripts() }))
            continue
        }
        val card = if (eager || id == currentRole || row.openingIds == "[]") lazyOf(card(id)) else stored { card(id) }
        val ids = Json.parseToJsonElement(row.openingIds.orEmpty()).jsonArray.map { it.jsonPrimitive.int }
        val openings = StoredList {
            Json.parseToJsonElement(card.value.openings).jsonArray.map { it.jsonPrimitive.content }
        }
        val scripts = if (eager || id == currentRole) lazyOf(scripts(id)) else stored { scripts(id) }
        val rules = StoredList {
            scripts.value?.let { Json.parseToJsonElement(it).scripts() } ?: run {
                val raw = card.value.original
                if (raw.isEmpty()) emptyList() else {
                    val root = Json.parseToJsonElement(raw.removePrefix("\uFEFF")).jsonObject
                    ((root["data"] as? JsonObject) ?: root).scriptList()
                }
            }
        }
        data.roles.add(Role(
            id = id, title = row.title, openings = openings,
            openingIds = ids.ifEmpty { openings.indices.toList() }, defaultOpening = row.chosen ?: 0,
            avatar = if (row.hasAvatar == true) LibraryImage.Stored(id, ::characterAvatar) else null,
            scripts = rules, detail = lazy {
                val content = card.value
                RoleText(content.bio, content.personality, content.scenario, content.examples, content.original.ifEmpty { null })
            }
        ))
    }
}

private suspend fun LibraryDao.addItem(item: LibraryItem) =
    addMissingLibrary(LibraryRow(item.id, item.kind.name, item.title))

// 首次访问时解析。已知条目数的世界书可直接读取 size。
internal class StoredList<T>(private val count: Int? = null, load: () -> List<T>) : AbstractList<T>() {
    private val content = lazy(load)
    val parsed get() = content.isInitialized()
    val knownSize get() = count ?: if (parsed) content.value.size else null
    override val size get() = count ?: content.value.size
    override fun get(index: Int) = content.value[index]
}

private suspend fun LibraryDao.readBooks(data: LibraryData) {
    for (row in worldBooks()) {
        val id = row.id
        val raw = stored { bookOriginal(id).orEmpty() }
        val imported = StoredList { readWorldBook(id, row.title, raw.value).entries }
        val original = WorldBook(id, row.title, imported, raw)
        data.worldBooks[id] = if (!row.edited) original else {
            val edited = StoredList(row.entryCount) {
                val saved = readStored { decodeEntries(entries(id), rules(id)) }
                if (raw.value.isEmpty()) saved else original.restoreLockedEntries(saved)
            }
            original.copy(entries = edited, cover = if (row.hasCover) LibraryImage.Stored(id, ::bookCover) else null)
        }
    }
}

private fun decodeEntries(rows: List<BookEntryRow>, rawRules: String?): List<WorldEntry> = buildList {
    val rules = rawRules?.let { Json.parseToJsonElement(it).jsonArray.map { row -> row.jsonObject.entryRules() } }.orEmpty()
    for (entry in rows) add(WorldEntry(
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

private fun WorldEntry.row(id: String, index: Int) = BookEntryRow(id, index, title, text,
    JsonArray(keys.map(::JsonPrimitive)).toString(), constant, enabled, caseSensitive,
    unsupported.orEmpty(), originalRule.orEmpty(), JsonArray(secondaryKeys.map(::JsonPrimitive)).toString(),
    condition.name, scanDepth, position.name, insertionOrder)

private suspend fun LibraryDao.writeRules(id: String, entries: List<WorldEntry>) {
    putBookRules(BookRulesRow(id, JsonArray(entries.map { it.rules.json() }).toString()))
}

private suspend fun LibraryDao.writeEntries(id: String, entries: List<WorldEntry>) {
    writeRules(id, entries)
    deleteBookEntryByBook(id)
    entries.forEachIndexed { index, entry -> putBookEntry(entry.row(id, index)) }
}

internal suspend fun ChatStore.saveEntry(
    book: WorldBook, index: Int, previous: WorldEntry?, drafts: LibraryDrafts?
) = writer.commit {
    val dao = library()
    val id = book.id
    if (drafts != null) dao.replaceDrafts(id, drafts)
    // 仅保存过导入原文的世界书，首次编辑时建立可独立更新的条目。
    if (!dao.hasBookEdit(id)) {
        dao.putBookEdit(BookEditRow(id, book.cover.replacement(id) ?: byteArrayOf()))
        dao.writeEntries(id, book.entries)
    } else {
        val entry = book.entries[index]
        dao.putBookEntry(entry.row(id, index))
        if (previous?.rules != entry.rules && dao.updateBookRule(id, index, entry.rules.json().toString()) == 0) {
            dao.writeRules(id, book.entries)
        }
    }
}

private suspend fun LibraryDao.readProfiles(data: LibraryData) {
    for (row in profiles()) {
        val id = row.id
        data.profiles[id] = if (!row.hasProfile) Persona(id, row.title)
            else Persona(id, row.title, "", if (row.hasAvatar == true) LibraryImage.Stored(id, ::personaAvatar) else null,
                stored { personaBio(id).orEmpty() })
    }
}

internal fun ChatStore.saveScripts(owner: String, scripts: List<RegexScript>) =
    writer.enqueue { library().putRegexScript(RegexScriptRow(owner, scripts.scriptsJson().toString())) }

// null 表示沿用同一条记录的图片，空数组表示无图。
private suspend fun LibraryImage?.replacement(id: String): ByteArray? = when {
    this == null -> byteArrayOf()
    this is LibraryImage.Stored && this.id == id -> null
    else -> read()
}

internal const val CardPermission = "tavernCard:"
internal const val PresetPermission = "tavernPreset:"
internal fun String.isScriptPermission() = startsWith(CardPermission) || startsWith(PresetPermission)

internal suspend fun ChatStore.saveCharacter(
    draft: CharacterDraft, drafts: LibraryDrafts = LibraryDrafts(), bookIds: List<String>? = draft.bookIds
) = writer.commit {
    val dao = library()
    val role = draft.role
    draft.allowCardScripts?.let { settings().putPreference(PreferenceRow(CardPermission + role.id, if (it) 1 else 0)) }
    dao.replaceDrafts(role.id, drafts)
    dao.upsertLibrary(LibraryRow(role.id, "Character", role.title))
    dao.saveCard(role.id, role.bio, role.personality, role.scenario, role.examples, JsonArray(role.openings.map(::JsonPrimitive)).toString(),
        role.defaultOpening, role.avatar.replacement(role.id), role.originalJson.orEmpty(),
        JsonArray(role.openingIds.map(::JsonPrimitive)).toString())
    dao.putRegexScript(RegexScriptRow(role.id, role.scripts.scriptsJson().toString()))
    draft.book?.let { book ->
        dao.insertLibrary(LibraryRow(book.id, "Book", book.title))
        dao.insertWorldBook(WorldBookRow(book.id, book.originalJson))
    }
    if (bookIds != null) {
        dao.deleteRoleBookByRole(role.id)
        for (book in bookIds) dao.insertRoleBook(RoleBookRow(role.id, book))
    }
}

// 编辑版与导入原文分别保存。删除最后一个条目后也保留空书。
internal suspend fun ChatStore.saveBook(
    book: WorldBook, added: Set<String>, removed: Set<String>, global: Boolean, drafts: LibraryDrafts = LibraryDrafts()
) = writer.commit {
    val dao = library()
    dao.replaceDrafts(book.id, drafts)
    dao.upsertLibrary(LibraryRow(book.id, "Book", book.title))
    if (book.originalJson.isNotEmpty()) dao.addMissingWorldBook(WorldBookRow(book.id, book.originalJson))
    book.cover.replacement(book.id)?.let { dao.putBookEdit(BookEditRow(book.id, it)) }
    dao.writeEntries(book.id, book.entries)
    if (global) dao.addMissingGlobalBook(GlobalBookRow(book.id))
    else dao.deleteGlobalBookByBook(book.id)
    for (id in removed) dao.deleteRoleBookByRoleAndBook(id, book.id)
    for (id in added) dao.insertRoleBook(RoleBookRow(id, book.id))
}

internal suspend fun ChatStore.savePersona(profile: Persona, asDefault: Boolean, bookIds: List<String>) = writer.commit {
    val dao = library()
    dao.upsertLibrary(LibraryRow(profile.id, "Persona", profile.name))
    val avatar = profile.avatar.replacement(profile.id)
    if (avatar == null) dao.updatePersonaBio(profile.id, profile.bio)
    else dao.putPersona(PersonaRow(profile.id, profile.bio, avatar))
    dao.deletePersonaBookByPersona(profile.id)
    for (book in bookIds) dao.insertPersonaBook(PersonaBookRow(profile.id, book))
    if (asDefault) dao.putPersonaUse(PersonaUseRow(0, 0, 0, profile.id))
}

internal fun ChatStore.assignChatBooks(chat: Int, selection: ChatBooks) {
    writer.writeTransaction {
        library().deleteChatBookByChat(chat)
        val linked = selection.linked.toSet()
        for (id in linked + selection.disabled) {
            library().insertChatBook(ChatBookRow(chat, id, id in linked, id in selection.disabled))
        }
    }
}

internal fun ChatStore.assignPersona(use: PersonaUse, id: String) =
    writer.enqueue { library().putPersonaUse(PersonaUseRow(use.chat, use.branch, use.node, id)) }

internal suspend fun ChatStore.delete(item: LibraryItem, replacement: LibraryItem?): Boolean = writer.commit {
    removeItem(item, replacement)
}

internal suspend fun ChatDatabase.removeItem(item: LibraryItem, replacement: LibraryItem?) {
    val dao = library()
    dao.deleteDrafts(item.id)
    when (item.kind) {
        Kind.Character -> {
            if (replacement != null) {
                conversations().clearRoleOpenings(item.id)
                conversations().updateChatRole(replacement.id, item.id)
            }
            art().removeOwner("role", item.id)
            dao.deleteRoleBookByRole(item.id)
            dao.deletePinnedRoleByRole(item.id)
            dao.deleteRegexScriptByOwner(item.id)
            dao.deleteCharacterCardById(item.id)
        }
        Kind.Persona -> {
            if (replacement != null) dao.updatePersonaUsePersona(replacement.id, item.id)
            conversations().clearSender(item.id)
            dao.deletePersonaBookByPersona(item.id)
            dao.deletePersonaById(item.id)
        }
        Kind.Book -> {
            dao.deleteRoleBookByBook(item.id)
            dao.deleteGlobalBookByBook(item.id)
            dao.deletePersonaBookByBook(item.id)
            dao.deleteChatBookByBook(item.id)
            dao.deleteWorldBookById(item.id)
            dao.deleteBookEditById(item.id)
            dao.deleteBookRulesByBook(item.id)
            dao.deleteBookEntryByBook(item.id)
        }
        Kind.Model -> {
            models().deleteModelUseByModel(item.id)
            models().deleteModelThinkingByModel(item.id)
            models().deleteModelLimitsByModel(item.id)
            models().deleteModelConfigById(item.id)
        }
    }
    dao.deleteLibraryById(item.id)
}

internal fun ChatStore.pin(role: Role, pinned: Boolean) {
    if (pinned) writer.enqueue { library().insertPinnedRole(PinnedRoleRow(role.id)) }
    else writer.enqueue { library().deletePinnedRoleByRole(role.id) }
}
