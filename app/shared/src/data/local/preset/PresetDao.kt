package io.github.kineks0_0.luminaweave.data.local.preset

import io.github.kineks0_0.luminaweave.data.local.database.PresetUseRow
import io.github.kineks0_0.luminaweave.data.local.database.PromptSettingRow
import androidx.room.*

@Dao
internal interface PresetDao {
    @Query("SELECT depth FROM prompt_setting WHERE preset=:preset")
    suspend fun presetDepth(preset: String): Int?

    @Query("SELECT * FROM preset_use")
    suspend fun presets(): List<PresetUseRow>

    @Query("SELECT * FROM prompt_setting ORDER BY rowid")
    suspend fun settings(): List<PromptSettingRow>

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

    @Query("DELETE FROM preset_use WHERE chat=:chat")
    suspend fun deletePresetUseByChat(chat: Int)

    @Insert
    suspend fun insertPresetUse(row: PresetUseRow)
}
