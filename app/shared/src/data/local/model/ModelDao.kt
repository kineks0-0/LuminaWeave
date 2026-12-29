package io.github.kineks0_0.luminaweave.data.local.model

import io.github.kineks0_0.luminaweave.data.local.database.*
import androidx.room.*

@Dao
internal interface ModelDao {
    @Query("SELECT data FROM model_catalog WHERE id=1")
    suspend fun catalog(): String?

    @Query("SELECT * FROM model_use")
    suspend fun models(): List<ModelUseRow>

    @Query("SELECT * FROM service")
    suspend fun services(): List<ServiceRow>

    @Query("""SELECT m.id,m.service,m.model,m.capacity,m.maxOutput,m.tokenizer,m.modalities,m.generation,t.levels,t.detected,t.defaultLevel,
        t.chat,t.compression,t.organization,t.title,t.enabled,l.maxInput,l.outputLimit,l.estimated FROM model_config m LEFT
        JOIN model_thinking t ON m.id=t.model LEFT JOIN model_limits l ON m.id=l.model""")
    suspend fun modelSettings(): List<ModelSettingView>

    @Query("DELETE FROM model_use WHERE chat=:chat")
    suspend fun deleteModelUseByChat(chat: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelUse(row: ModelUseRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putService(row: ServiceRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelThinking(row: ModelThinkingRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelCatalog(row: ModelCatalogRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelConfig(row: ModelConfigRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putModelLimits(row: ModelLimitsRow)

    @Query("DELETE FROM model_use WHERE model=:model")
    suspend fun deleteModelUseByModel(model: String)

    @Query("DELETE FROM model_thinking WHERE model=:model")
    suspend fun deleteModelThinkingByModel(model: String)

    @Query("DELETE FROM model_limits WHERE model=:model")
    suspend fun deleteModelLimitsByModel(model: String)

    @Query("DELETE FROM model_config WHERE id=:id")
    suspend fun deleteModelConfigById(id: String)

    @Query("DELETE FROM service WHERE id=:id")
    suspend fun deleteService(id: String)

    @Insert
    suspend fun insertModelUse(row: ModelUseRow)
}

internal class ModelSettingView(
    val id: String,
    val service: String,
    val model: String,
    val capacity: Int,
    val maxOutput: Int,
    val tokenizer: String?,
    val modalities: String?,
    val generation: String?,
    val levels: String?,
    val detected: Boolean?,
    val defaultLevel: String?,
    val chat: String?,
    val compression: String?,
    val organization: String?,
    val title: String?,
    val enabled: Boolean?,
    val maxInput: Int?,
    val outputLimit: Int?,
    val estimated: Boolean?,
)
