package io.github.kineks0_0.luminaweave.data.local

import androidx.room.*

@Dao
internal interface ChatDao {
    @Query("SELECT * FROM request_part WHERE chat=:chat ORDER BY position")
    suspend fun requestParts(chat: Int): List<RequestPartRow>

    @Query("SELECT * FROM request_scope WHERE chat=:chat")
    suspend fun requestScope(chat: Int): RequestScopeRow?

    @Query("SELECT * FROM chat ORDER BY recent DESC")
    suspend fun chats(): List<ChatRow>

    @Query("SELECT * FROM preference")
    suspend fun preferences(): List<PreferenceRow>

    @Query("SELECT * FROM update_settings WHERE id=1")
    suspend fun updates(): UpdateSettingsRow?

    @Query("SELECT data FROM model_catalog WHERE id=1")
    suspend fun catalog(): String?

    @Query("""SELECT p.id,p.manifest,p.script,p.enabled,s.defaultEnabled FROM developer_plugin p LEFT JOIN
        plugin_setting s ON p.id=s.plugin ORDER BY p.rowid""")
    suspend fun plugins(): List<PluginView>

    @Query("SELECT * FROM chat_plugin")
    suspend fun pluginOverrides(): List<ChatPluginRow>

    @Query("SELECT * FROM plugin_view")
    suspend fun pluginViews(): List<PluginViewRow>

    @Query("SELECT * FROM tavern_scope")
    suspend fun scopes(): List<TavernScopeRow>

    @Query("""SELECT chat,branch,message,revision,page,width,height,replyHeight,layout,length(picture) AS bytes FROM
        web_frame ORDER BY rowid""")
    suspend fun frameSizes(): List<FrameSizeView>

    @Query("SELECT depth FROM prompt_setting WHERE preset=:preset")
    suspend fun presetDepth(preset: String): Int?

    @Query("SELECT * FROM message_extension WHERE chat=:chat")
    suspend fun extensions(chat: Int): List<MessageExtensionRow>

    @Query("SELECT * FROM message WHERE chat=:chat")
    suspend fun messages(chat: Int): List<MessageRow>

    @Query("SELECT * FROM branch WHERE chat=:chat ORDER BY id")
    suspend fun branches(chat: Int): List<BranchRow>

    @Query("SELECT * FROM chat_summary WHERE chat=:chat ORDER BY branch,version")
    suspend fun summaries(chat: Int): List<ChatSummaryRow>

    @Query("SELECT * FROM library ORDER BY rowid")
    suspend fun libraryItems(): List<LibraryRow>

    @Query("SELECT * FROM role_book ORDER BY rowid")
    suspend fun roleBooks(): List<RoleBookRow>

    @Query("SELECT * FROM pinned_role ORDER BY rowid")
    suspend fun pinnedRoles(): List<PinnedRoleRow>

    @Query("SELECT * FROM persona_use")
    suspend fun personas(): List<PersonaUseRow>

    @Query("SELECT * FROM preset_use")
    suspend fun presets(): List<PresetUseRow>

    @Query("SELECT * FROM prompt_setting ORDER BY rowid")
    suspend fun settings(): List<PromptSettingRow>

    @Query("SELECT * FROM model_use")
    suspend fun models(): List<ModelUseRow>

    @Query("SELECT * FROM service")
    suspend fun services(): List<ServiceRow>

    @Query("""SELECT m.id,m.service,m.model,m.capacity,m.maxOutput,t.levels,t.detected,t.defaultLevel,
        t.chat,t.compression,t.organization,t.title,l.maxInput,l.outputLimit,l.estimated FROM model_config m LEFT
        JOIN model_thinking t ON m.id=t.model LEFT JOIN model_limits l ON m.id=l.model""")
    suspend fun modelSettings(): List<ModelSettingView>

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

    @Query("""SELECT picture FROM web_frame WHERE chat=:chat AND branch=:branch AND message=:message AND page=:page AND
        revision=:revision AND html=:html""")
    suspend fun picture(chat: Int, branch: Int, message: Int, page: Int, revision: Int, html: String): ByteArray?

    @Insert
    suspend fun insertPreference(row: PreferenceRow)

    @Query("UPDATE message SET sender=:sender WHERE chat=:chat AND id=:id")
    suspend fun updateMessageSender(sender: String?, chat: Int, id: Int)

    @Query("UPDATE branch SET opening=:opening WHERE chat=:chat AND id=:id")
    suspend fun updateBranchOpening(opening: Int, chat: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRegexScript(row: RegexScriptRow)

    @Query("DELETE FROM developer_plugin WHERE id=:id")
    suspend fun deleteDeveloperPluginById(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDeveloperPlugin(row: DeveloperPluginRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTavernScope(row: TavernScopeRow)

    @Upsert
    suspend fun upsertDeveloperPlugin(row: DeveloperPluginRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPluginSetting(row: PluginSettingRow)

    @Query("DELETE FROM chat_plugin WHERE chat=:chat AND plugin=:plugin")
    suspend fun deleteChatPluginByChatAndPlugin(chat: Int, plugin: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putChatPlugin(row: ChatPluginRow)

    @Query("DELETE FROM plugin_view WHERE chat=:chat")
    suspend fun deletePluginViewByChat(chat: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPluginView(row: PluginViewRow)

    @Query("DELETE FROM plugin_view WHERE plugin=:plugin")
    suspend fun deletePluginViewByPlugin(plugin: String)

    @Query("DELETE FROM chat_plugin WHERE plugin=:plugin")
    suspend fun deleteChatPluginByPlugin(plugin: String)

    @Query("DELETE FROM plugin_setting WHERE plugin=:plugin")
    suspend fun deletePluginSettingByPlugin(plugin: String)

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
    suspend fun putPresetUse(row: PresetUseRow)

    @Query("""INSERT INTO
        prompt_setting(preset,character,persona,examples,books,historyLimit,title,blocks,keepRecent,compression)
        VALUES(:preset,:character,:persona,:examples,:books,:historyLimit,:title,:blocks,:keepRecent,:compression)
        ON CONFLICT(preset) DO UPDATE SET character=excluded.character,persona=excluded.persona,
        examples=excluded.examples,books=excluded.books,historyLimit=excluded.historyLimit,
        title=excluded.title,blocks=excluded.blocks,keepRecent=excluded.keepRecent,compression=excluded.compression""")
    suspend fun savePrompt(
        preset: String,
        character: Boolean,
        persona: Boolean,
        examples: Boolean,
        books: Boolean,
        historyLimit: Int,
        title: String?,
        blocks: String?,
        keepRecent: Int,
        compression: String?
    )

    @Query("UPDATE preset_use SET preset=:preset WHERE preset=:oldPreset")
    suspend fun updatePresetUsePreset(preset: String, oldPreset: String)

    @Query("DELETE FROM prompt_setting WHERE preset=:preset")
    suspend fun deletePromptSettingByPreset(preset: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPreference(row: PreferenceRow)

    @Query("DELETE FROM model_use WHERE chat=:chat")
    suspend fun deleteModelUseByChat(chat: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelUse(row: ModelUseRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putService(row: ServiceRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelThinking(row: ModelThinkingRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putUpdateSettings(row: UpdateSettingsRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelCatalog(row: ModelCatalogRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLibrary(row: LibraryRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelConfig(row: ModelConfigRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelLimits(row: ModelLimitsRow)

    @Query("DELETE FROM request_part WHERE chat=:chat")
    suspend fun deleteRequestPartByChat(chat: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRequestScope(row: RequestScopeRow)

    @Insert
    suspend fun insertRequestPart(row: RequestPartRow)

    @Query("UPDATE branch SET opening=-1 WHERE chat IN (SELECT id FROM chat WHERE role=:role)")
    suspend fun clearRoleOpenings(role: String)

    @Query("UPDATE chat SET role=:role WHERE role=:oldRole")
    suspend fun updateChatRole(role: String, oldRole: String)

    @Query("DELETE FROM pinned_role WHERE role=:role")
    suspend fun deletePinnedRoleByRole(role: String)

    @Query("DELETE FROM regex_script WHERE owner=:owner")
    suspend fun deleteRegexScriptByOwner(owner: String)

    @Query("DELETE FROM character_card WHERE id=:id")
    suspend fun deleteCharacterCardById(id: String)

    @Query("UPDATE persona_use SET persona=:persona WHERE persona=:oldPersona")
    suspend fun updatePersonaUsePersona(persona: String, oldPersona: String)

    @Query("UPDATE message SET sender='' WHERE sender=:sender")
    suspend fun clearSender(sender: String?)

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

    @Query("DELETE FROM model_use WHERE model=:model")
    suspend fun deleteModelUseByModel(model: String)

    @Query("DELETE FROM model_thinking WHERE model=:model")
    suspend fun deleteModelThinkingByModel(model: String)

    @Query("DELETE FROM model_limits WHERE model=:model")
    suspend fun deleteModelLimitsByModel(model: String)

    @Query("DELETE FROM model_config WHERE id=:id")
    suspend fun deleteModelConfigById(id: String)

    @Query("DELETE FROM service WHERE id NOT IN (SELECT service FROM model_config)")
    suspend fun deleteUnusedServices()

    @Query("DELETE FROM library WHERE id=:id")
    suspend fun deleteLibraryById(id: String)

    @Insert
    suspend fun insertPinnedRole(row: PinnedRoleRow)

    @Query("UPDATE chat SET title=:title WHERE id=:id")
    suspend fun updateChatTitle(title: String, id: Int)

    @Query("DELETE FROM persona_use WHERE chat=:chat AND branch=:branch AND node=:node")
    suspend fun deletePersonaUseByChatAndBranchAndNode(chat: Int, branch: Int, node: Int)

    @Query("DELETE FROM web_frame WHERE chat=:chat AND message=:message")
    suspend fun deleteWebFrameByChatAndMessage(chat: Int, message: Int)

    @Query("UPDATE message SET body=:body, revision=:revision WHERE chat=:chat AND id=:id")
    suspend fun updateMessageBody(body: String, revision: Int, chat: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMessageExtension(row: MessageExtensionRow)

    @Query("""INSERT OR REPLACE INTO message_extension SELECT chat,id,:owner,revision,:payload FROM message WHERE
        chat=:chat AND id=:message AND revision=:revision""")
    suspend fun insertMessageExtension(owner: String, payload: String, chat: Int, message: Int, revision: Int)

    @Query("DELETE FROM web_frame WHERE chat=:chat")
    suspend fun deleteWebFrameByChat(chat: Int)

    @Query("DELETE FROM message_extension WHERE chat=:chat")
    suspend fun deleteMessageExtensionByChat(chat: Int)

    @Query("DELETE FROM message WHERE chat=:chat")
    suspend fun deleteMessageByChat(chat: Int)

    @Query("DELETE FROM branch WHERE chat=:chat")
    suspend fun deleteBranchByChat(chat: Int)

    @Query("DELETE FROM persona_use WHERE chat=:chat")
    suspend fun deletePersonaUseByChat(chat: Int)

    @Query("DELETE FROM preset_use WHERE chat=:chat")
    suspend fun deletePresetUseByChat(chat: Int)

    @Query("DELETE FROM request_scope WHERE chat=:chat")
    suspend fun deleteRequestScopeByChat(chat: Int)

    @Query("DELETE FROM chat_summary WHERE chat=:chat")
    suspend fun deleteChatSummaryByChat(chat: Int)

    @Query("DELETE FROM chat_plugin WHERE chat=:chat")
    suspend fun deleteChatPluginByChat(chat: Int)

    @Query("DELETE FROM chat WHERE id=:id")
    suspend fun deleteChatById(id: Int)

    @Query("INSERT INTO chat VALUES(:id,:role,:title,:time,(SELECT coalesce(max(recent),0)+1 FROM chat),:active,0)")
    suspend fun insertChat(id: Int, role: String, title: String, time: String, active: Int)

    @Insert
    suspend fun insertPersonaUse(row: PersonaUseRow)

    @Insert
    suspend fun insertModelUse(row: ModelUseRow)

    @Insert
    suspend fun insertPresetUse(row: PresetUseRow)

    @Insert
    suspend fun insertBranch(row: BranchRow)

    @Query("UPDATE chat SET recent=(SELECT max(recent)+1 FROM chat), time=:time WHERE id=:id")
    suspend fun updateChatRecent(time: String, id: Int)

    @Query("UPDATE chat SET active=:active, node=:node WHERE id=:id")
    suspend fun updateChatActive(active: Int, node: Int, id: Int)

    @Query("UPDATE branch SET visited=:visited,position=:position WHERE chat=:chat AND id=:id")
    suspend fun updateBranchVisited(visited: Long, position: Int, chat: Int, id: Int)

    @Query("DELETE FROM web_frame")
    suspend fun deleteWebFrame()

    @Query("DELETE FROM web_frame WHERE rowid IN (SELECT rowid FROM web_frame ORDER BY rowid DESC LIMIT -1 OFFSET :limit)")
    suspend fun trimFrames(limit: Int)

    @Query("""INSERT OR REPLACE INTO web_frame SELECT
        chat,:branch,id,revision,:page,:width,:height,:replyHeight,:layout,:html,:picture FROM message WHERE
        chat=:chat AND id=:message AND revision=:revision AND NOT EXISTS (SELECT 1 FROM preference WHERE
        name='webPreview' AND enabled=0)""")
    suspend fun insertWebFrame(
        branch: Int,
        page: Int,
        width: Int,
        height: Int,
        replyHeight: Int,
        layout: String,
        html: String,
        picture: ByteArray,
        chat: Int,
        message: Int,
        revision: Int
    )

    @Query("INSERT OR REPLACE INTO preference VALUES('pageMinHeight',:minimum),('pageMaxHeight',:maximum)")
    suspend fun setPageHeight(minimum: Int, maximum: Int)

    @Query("UPDATE branch SET draft=:draft WHERE chat=:chat AND id=:id")
    suspend fun updateBranchDraft(draft: String, chat: Int, id: Int)

    @Query("UPDATE message SET body=:body, interrupted=:interrupted WHERE chat=:chat AND id=:id")
    suspend fun updateReply(body: String, interrupted: Boolean, chat: Int, id: Int)

    @Query("DELETE FROM message WHERE chat=:chat AND id=:id")
    suspend fun deleteMessageByChatAndId(chat: Int, id: Int)

    @Query("UPDATE branch SET tip=:tip,draft=:draft,waiting=0 WHERE chat=:chat AND id=:id")
    suspend fun updateBranchTip(tip: Int, draft: String, chat: Int, id: Int)

    @Insert
    suspend fun insertChatSummary(row: ChatSummaryRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBranch(row: BranchRow)

    @Query("UPDATE chat SET active=:active, node=0 WHERE id=:id")
    suspend fun activateBranch(active: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingMessageExtension(row: MessageExtensionRow)

    @Query("UPDATE branch SET draft='' WHERE chat=:chat AND id=:id")
    suspend fun clearDraft(chat: Int, id: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissingMessage(row: MessageRow)

    @Query("SELECT enabled FROM preference WHERE name='legacyVersion'")
    suspend fun legacyVersion(): Int?

    @Query("DELETE FROM preference WHERE name='legacyVersion'")
    suspend fun clearLegacyVersion()

    @Query("SELECT w.* FROM world_book w JOIN book_edit b ON b.id=w.id")
    suspend fun legacyBooks(): List<WorldBookRow>
}

internal class PluginView(
    val id: String,
    val manifest: String?,
    val script: String?,
    val enabled: Boolean,
    val defaultEnabled: Boolean?,
)

internal class FrameSizeView(
    val chat: Int,
    val branch: Int,
    val message: Int,
    val revision: Int,
    val page: Int,
    val width: Int,
    val height: Int,
    val replyHeight: Int,
    val layout: String,
    val bytes: Int,
)

internal class ModelSettingView(
    val id: String,
    val service: String,
    val model: String,
    val capacity: Int,
    val maxOutput: Int,
    val levels: String?,
    val detected: Boolean?,
    val defaultLevel: String?,
    val chat: String?,
    val compression: String?,
    val organization: String?,
    val title: String?,
    val maxInput: Int?,
    val outputLimit: Int?,
    val estimated: Boolean?,
)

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
