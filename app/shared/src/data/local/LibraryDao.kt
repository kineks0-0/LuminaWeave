package io.github.kineks0_0.luminaweave.data.local

import androidx.room.*

@Dao
internal interface LibraryDao {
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

    @Query("""SELECT
        l.id,l.title,c.bio,c.personality,c.scenario,c.examples,c.openings,c.chosen,c.avatar,c.original,c.openingIds
        FROM library l LEFT JOIN character_card c ON c.id=l.id WHERE l.kind='Character' ORDER BY l.rowid""")
    suspend fun cards(): List<CardView>

    @Query("SELECT w.id,l.title,w.original FROM world_book w JOIN library l ON l.id=w.id")
    suspend fun worldBooks(): List<WorldBookView>

    @Query("SELECT b.id,l.title,b.cover FROM book_edit b JOIN library l ON l.id=b.id")
    suspend fun editedBooks(): List<EditedBookView>

    @Query("SELECT rules FROM book_rules WHERE book=:book")
    suspend fun rules(book: String): String?

    @Query("SELECT * FROM book_entry WHERE book=:book ORDER BY position")
    suspend fun entries(book: String): List<BookEntryRow>

    @Query("SELECT l.id,l.title,p.bio,p.avatar FROM library l LEFT JOIN persona p ON p.id=l.id WHERE l.kind='Persona'")
    suspend fun profiles(): List<ProfileView>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRegexScript(row: RegexScriptRow)

    @Upsert
    suspend fun upsertLibrary(row: LibraryRow)

    @Query("""INSERT INTO character_card
        VALUES(:id,:bio,:personality,:scenario,:examples,:openings,:chosen,:avatar,:original,:openingIds) ON
        CONFLICT(id) DO UPDATE SET
        bio=excluded.bio,personality=excluded.personality,scenario=excluded.scenario,examples=excluded.examples,
        openings=excluded.openings,chosen=excluded.chosen,avatar=excluded.avatar,openingIds=excluded.openingIds""")
    suspend fun saveCard(
        id: String,
        bio: String,
        personality: String,
        scenario: String,
        examples: String,
        openings: String,
        chosen: Int,
        avatar: ByteArray,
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

    @Insert
    suspend fun insertBookEntry(row: BookEntryRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPersona(row: PersonaRow)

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

internal class CardView(
    val id: String,
    val title: String,
    val bio: String?,
    val personality: String?,
    val scenario: String?,
    val examples: String?,
    val openings: String?,
    val chosen: Int?,
    val avatar: ByteArray?,
    val original: String?,
    val openingIds: String?,
)

internal class WorldBookView(
    val id: String,
    val title: String,
    val original: String,
)

internal class EditedBookView(
    val id: String,
    val title: String,
    val cover: ByteArray,
)

internal class ProfileView(
    val id: String,
    val title: String,
    val bio: String?,
    val avatar: ByteArray?,
)
