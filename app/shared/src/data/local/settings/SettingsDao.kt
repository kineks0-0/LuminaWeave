package io.github.kineks0_0.luminaweave.data.local.settings

import io.github.kineks0_0.luminaweave.data.local.database.PreferenceRow
import io.github.kineks0_0.luminaweave.data.local.database.UpdateSettingsRow
import androidx.room.*

@Dao
internal interface SettingsDao {
    @Query("SELECT * FROM preference")
    suspend fun preferences(): List<PreferenceRow>

    @Query("SELECT * FROM update_settings WHERE id=1")
    suspend fun updates(): UpdateSettingsRow?

    @Insert
    suspend fun insertPreference(row: PreferenceRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPreference(row: PreferenceRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putUpdateSettings(row: UpdateSettingsRow)

    @Query("INSERT OR REPLACE INTO preference VALUES('pageMinHeight',:minimum),('pageMaxHeight',:maximum)")
    suspend fun setPageHeight(minimum: Int, maximum: Int)

    @Query("SELECT enabled FROM preference WHERE name='legacyVersion'")
    suspend fun legacyVersion(): Int?

    @Query("DELETE FROM preference WHERE name='legacyVersion'")
    suspend fun clearLegacyVersion()
}
