package io.github.kineks0_0.luminaweave.data.local.library

import io.github.kineks0_0.luminaweave.data.local.database.*
import androidx.room.*

@Dao
internal interface LibraryDao {
    @Query("SELECT * FROM editor_draft")
    suspend fun drafts(): List<EditorDraftRow>

    @Insert
    suspend fun insertDraft(row: EditorDraftRow)

    @Query("DELETE FROM editor_draft WHERE owner=:owner")
    suspend fun deleteDrafts(owner: String)

    @Query("UPDATE character_card SET avatar=X'' WHERE id=:id")
    suspend fun removeAvatar(id: String)

    @Query("UPDATE persona SET avatar=X'' WHERE id=:id")
    suspend fun removePersonaAvatar(id: String)

    @Query("UPDATE book_edit SET cover=X'' WHERE id=:id")
    suspend fun removeCover(id: String)

    @Query("SELECT avatar FROM character_card WHERE id=:id")
    suspend fun characterAvatar(id: String): ByteArray?

    @Query("SELECT avatar FROM persona WHERE id=:id")
    suspend fun personaAvatar(id: String): ByteArray?

    @Query("SELECT cover FROM book_edit WHERE id=:id")
    suspend fun bookCover(id: String): ByteArray?

    @Query("""SELECT l.id, substr(coalesce(c.bio,p.bio),1,120) AS preview FROM library l
        LEFT JOIN character_card c ON c.id=l.id
        LEFT JOIN persona p ON p.id=l.id
        WHERE l.kind=:kind AND (:query='' OR instr(lower(l.title), lower(:query))>0)
        ORDER BY l.id=:preferred DESC,l.rowid LIMIT :limit""")
    fun shelf(kind: String, query: String, preferred: String?, limit: Int): kotlinx.coroutines.flow.Flow<List<ShelfPreview>>

    @Query("SELECT * FROM library ORDER BY rowid")
    suspend fun libraryItems(): List<LibraryRow>

    @Query("SELECT * FROM role_book ORDER BY rowid")
    suspend fun roleBooks(): List<RoleBookRow>

    @Query("SELECT * FROM pinned_role ORDER BY rowid")
    suspend fun pinnedRoles(): List<PinnedRoleRow>

    @Query("SELECT * FROM persona_use")
    suspend fun personas(): List<PersonaUseRow>

    @Query("SELECT * FROM global_book ORDER BY rowid")
    suspend fun globalBooks(): List<GlobalBookRow>

    @Query("SELECT * FROM persona_book ORDER BY rowid")
    suspend fun personaBooks(): List<PersonaBookRow>

    @Query("SELECT * FROM chat_book ORDER BY rowid")
    suspend fun chatBooks(): List<ChatBookRow>

    @Query("SELECT scripts FROM regex_script WHERE owner=:owner")
    suspend fun scripts(owner: String): String?

    @Query("""SELECT l.id,l.title,c.id IS NOT NULL AS hasCard,c.chosen,
        length(c.avatar)>0 AS hasAvatar,c.openingIds
        FROM library l LEFT JOIN character_card c ON c.id=l.id
        WHERE l.kind='Character' ORDER BY l.rowid""")
    suspend fun cards(): List<CardView>

    @Query("""SELECT bio,personality,scenario,examples,openings,original
        FROM character_card WHERE id=:id""")
    suspend fun card(id: String): CardDetail

    @Query("""SELECT l.id,l.title,b.id IS NOT NULL AS edited,coalesce(length(b.cover),0)>0 AS hasCover,
        CASE WHEN b.id IS NOT NULL THEN (SELECT count(*) FROM book_entry e WHERE e.book=l.id) END AS entryCount
        FROM library l LEFT JOIN world_book w ON w.id=l.id LEFT JOIN book_edit b ON b.id=l.id
        WHERE w.id IS NOT NULL OR b.id IS NOT NULL""")
    suspend fun worldBooks(): List<WorldBookView>

    @Query("SELECT original FROM world_book WHERE id=:id")
    suspend fun bookOriginal(id: String): String?

    @Query("SELECT bio FROM persona WHERE id=:id")
    suspend fun personaBio(id: String): String?

    @Query("SELECT rules FROM book_rules WHERE book=:book")
    suspend fun rules(book: String): String?

    @Query("SELECT * FROM book_entry WHERE book=:book ORDER BY position")
    suspend fun entries(book: String): List<BookEntryRow>

    @Query("SELECT l.id,l.title,p.id IS NOT NULL AS hasProfile,length(p.avatar)>0 AS hasAvatar FROM library l LEFT JOIN persona p ON p.id=l.id WHERE l.kind='Persona'")
    suspend fun profiles(): List<ProfileView>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRegexScript(row: RegexScriptRow)

    @Upsert
    suspend fun upsertLibrary(row: LibraryRow)

    @Query("""INSERT INTO character_card
        VALUES(:id,:bio,:personality,:scenario,:examples,:openings,:chosen,
            coalesce(:avatar, (SELECT avatar FROM character_card WHERE id=:id)),:original,:openingIds) ON
        CONFLICT(id) DO UPDATE SET
        bio=excluded.bio,personality=excluded.personality,scenario=excluded.scenario,examples=excluded.examples,
        openings=excluded.openings,chosen=excluded.chosen,avatar=excluded.avatar,original=excluded.original,openingIds=excluded.openingIds""")
    suspend fun saveCard(
        id: String,
        bio: String,
        personality: String,
        scenario: String,
        examples: String,
        openings: String,
        chosen: Int,
        avatar: ByteArray?,
        original: String,
        openingIds: String
    )

    @Insert
    suspend fun insertLibrary(row: LibraryRow)

    @Insert
    suspend fun insertWorldBook(row: WorldBookRow)

    @Query("DELETE FROM role_book WHERE role=:role")
    suspend fun deleteRoleBookByRole(role: String)

    @Insert
    suspend fun insertRoleBook(row: RoleBookRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingLibrary(row: LibraryRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingWorldBook(row: WorldBookRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBookEdit(row: BookEditRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingGlobalBook(row: GlobalBookRow)

    @Query("DELETE FROM global_book WHERE book=:book")
    suspend fun deleteGlobalBookByBook(book: String)

    @Query("DELETE FROM role_book WHERE role=:role AND book=:book")
    suspend fun deleteRoleBookByRoleAndBook(role: String, book: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBookRules(row: BookRulesRow)

    @Query("DELETE FROM book_entry WHERE book=:book")
    suspend fun deleteBookEntryByBook(book: String)

    @Query("SELECT EXISTS(SELECT 1 FROM book_edit WHERE id=:id)")
    suspend fun hasBookEdit(id: String): Boolean

    @Upsert
    suspend fun putBookEntry(row: BookEntryRow)

    @Query("""UPDATE book_rules SET rules=json_set(rules, '$[' || :position || ']', json(:rule))
        WHERE book=:id AND json_array_length(rules) >= :position""")
    suspend fun updateBookRule(id: String, position: Int, rule: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPersona(row: PersonaRow)

    @Query("UPDATE persona SET bio=:bio WHERE id=:id")
    suspend fun updatePersonaBio(id: String, bio: String)

    @Query("DELETE FROM persona_book WHERE persona=:persona")
    suspend fun deletePersonaBookByPersona(persona: String)

    @Insert
    suspend fun insertPersonaBook(row: PersonaBookRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPersonaUse(row: PersonaUseRow)

    @Query("DELETE FROM chat_book WHERE chat=:chat")
    suspend fun deleteChatBookByChat(chat: Int)

    @Insert
    suspend fun insertChatBook(row: ChatBookRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLibrary(row: LibraryRow)

    @Query("DELETE FROM pinned_role WHERE role=:role")
    suspend fun deletePinnedRoleByRole(role: String)

    @Query("DELETE FROM regex_script WHERE owner=:owner")
    suspend fun deleteRegexScriptByOwner(owner: String)

    @Query("DELETE FROM character_card WHERE id=:id")
    suspend fun deleteCharacterCardById(id: String)

    @Query("UPDATE persona_use SET persona=:persona WHERE persona=:oldPersona")
    suspend fun updatePersonaUsePersona(persona: String, oldPersona: String)

    @Query("DELETE FROM persona WHERE id=:id")
    suspend fun deletePersonaById(id: String)

    @Query("DELETE FROM role_book WHERE book=:book")
    suspend fun deleteRoleBookByBook(book: String)

    @Query("DELETE FROM persona_book WHERE book=:book")
    suspend fun deletePersonaBookByBook(book: String)

    @Query("DELETE FROM chat_book WHERE book=:book")
    suspend fun deleteChatBookByBook(book: String)

    @Query("DELETE FROM world_book WHERE id=:id")
    suspend fun deleteWorldBookById(id: String)

    @Query("DELETE FROM book_edit WHERE id=:id")
    suspend fun deleteBookEditById(id: String)

    @Query("DELETE FROM book_rules WHERE book=:book")
    suspend fun deleteBookRulesByBook(book: String)

    @Query("DELETE FROM library WHERE id=:id")
    suspend fun deleteLibraryById(id: String)

    @Insert
    suspend fun insertPinnedRole(row: PinnedRoleRow)

    @Query("DELETE FROM persona_use WHERE chat=:chat AND branch=:branch AND node=:node")
    suspend fun deletePersonaUseByChatAndBranchAndNode(chat: Int, branch: Int, node: Int)

    @Query("DELETE FROM persona_use WHERE chat=:chat")
    suspend fun deletePersonaUseByChat(chat: Int)

    @Insert
    suspend fun insertPersonaUse(row: PersonaUseRow)

    @Query("SELECT w.* FROM world_book w JOIN book_edit b ON b.id=w.id")
    suspend fun legacyBooks(): List<WorldBookRow>
}

internal data class ShelfPreview(val id: String, val preview: String?)

internal class CardView(
    val id: String,
    val title: String,
    val hasCard: Boolean,
    val chosen: Int?,
    val hasAvatar: Boolean?,
    val openingIds: String?,
)

internal class CardDetail(
    val bio: String, val personality: String, val scenario: String, val examples: String,
    val openings: String, val original: String,
)

internal class WorldBookView(
    val id: String,
    val title: String,
    val entryCount: Int?,
    val edited: Boolean,
    val hasCover: Boolean,
)

internal class ProfileView(
    val id: String,
    val title: String,
    val hasProfile: Boolean,
    val hasAvatar: Boolean?,
)
