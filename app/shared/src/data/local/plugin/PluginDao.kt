package io.github.kineks0_0.luminaweave.data.local.plugin

import io.github.kineks0_0.luminaweave.data.local.database.*
import androidx.room.*

@Dao
internal interface PluginDao {
    @Query("""SELECT p.id,p.manifest,p.script,p.enabled,s.defaultEnabled FROM developer_plugin p LEFT JOIN
        plugin_setting s ON p.id=s.plugin ORDER BY p.rowid""")
    suspend fun plugins(): List<PluginView>

    @Query("SELECT * FROM chat_plugin")
    suspend fun pluginOverrides(): List<ChatPluginRow>

    @Query("SELECT * FROM plugin_view")
    suspend fun pluginViews(): List<PluginViewRow>

    @Query("SELECT * FROM tavern_scope")
    suspend fun scopes(): List<TavernScopeRow>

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

    @Query("DELETE FROM chat_plugin WHERE chat=:chat")
    suspend fun deleteChatPluginByChat(chat: Int)
}

internal class PluginView(
    val id: String,
    val manifest: String?,
    val script: String?,
    val enabled: Boolean,
    val defaultEnabled: Boolean?,
)
