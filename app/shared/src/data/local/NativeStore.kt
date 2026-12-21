package io.github.kineks0_0.luminaweave.data.local

import androidx.room.*

@Entity(tableName = "memory_operation", primaryKeys = ["chat", "sequence"])
internal data class MemoryRow(
    val chat: Int, val sequence: Int, val message: Int, val revision: Int,
    val fact: String, val content: String?, val time: Long
)

@Entity(tableName = "native_data", primaryKeys = ["chat", "plugin", "name"])
internal data class NativeRow(val chat: Int, val plugin: String, val name: String, val value: String)
