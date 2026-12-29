package io.github.kineks0_0.luminaweave.data.local.plugin

import androidx.room.*

@Entity(tableName = "memory_operation", primaryKeys = ["chat", "sequence"])
internal data class MemoryRow(
    val chat: Int, val sequence: Int, val message: Int, val revision: Int,
    val fact: String, val content: String?, val time: Long, val details: String? = null,
    @ColumnInfo(defaultValue = "0") val memoryVersion: Int = 0
)

@Entity(tableName = "native_data", primaryKeys = ["chat", "plugin", "name"])
internal data class NativeRow(val chat: Int, val plugin: String, val name: String, val value: String)

@Dao
internal interface NativeDao {
    @Query("SELECT * FROM native_data")
    suspend fun settings(): List<NativeRow>

    @Query("SELECT * FROM native_data WHERE chat=:chat")
    suspend fun settings(chat: Int): List<NativeRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: NativeRow)

    @Query("SELECT * FROM memory_operation ORDER BY chat, sequence")
    suspend fun operations(): List<MemoryRow>

    @Query("SELECT * FROM memory_operation WHERE chat=:chat ORDER BY sequence")
    suspend fun operations(chat: Int): List<MemoryRow>

    @Insert
    suspend fun append(rows: List<MemoryRow>)

    @Upsert
    suspend fun saveOperations(rows: List<MemoryRow>)

    @Query("UPDATE branch SET memoryVersion=:version, previousMemoryVersion=:previous WHERE chat=:chat AND id=:branch")
    suspend fun switchMemory(chat: Int, branch: Int, version: Int, previous: Int?): Int

    @Query("DELETE FROM memory_operation WHERE chat=:chat AND memoryVersion=:version")
    suspend fun deleteVersion(chat: Int, version: Int)

    @Query("DELETE FROM native_data WHERE chat=:chat AND plugin LIKE :prefix || '%'")
    suspend fun deleteProgress(chat: Int, prefix: String)

    @Query("DELETE FROM memory_operation WHERE chat=:chat")
    suspend fun deleteMemory(chat: Int)

    @Query("DELETE FROM native_data WHERE chat=:chat")
    suspend fun deleteData(chat: Int)
}
