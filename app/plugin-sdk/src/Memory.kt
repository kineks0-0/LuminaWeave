package io.github.kineks0_0.luminaweave.sdk

import kotlinx.serialization.json.JsonObject

data class Fact(
    val id: String, val content: String, val message: Int, val time: Long,
    val path: String = "", val table: String? = null, val fields: Map<String, String> = emptyMap()
)

data class MemoryColumn(val id: String, val label: String, val type: String = "text", val unit: String = "")
data class MemoryRecord(val fact: Fact, val recordedAt: Int, val source: IntRange?)
data class MemoryTable(val id: String, val label: String, val columns: List<MemoryColumn>, val rows: List<MemoryRecord>)

/** 更新时未传入的字段沿用旧值，显式 null 清空。仅传入 ID 和空正文表示遗忘。 */
data class Change(
    val id: String?, val content: String?, val path: String? = null, val table: String? = null,
    val fields: Map<String, String?> = emptyMap(), val columns: List<MemoryColumn> = emptyList()
) {
    val forget get() = content == null && path == null && table == null && fields.isEmpty()
}

interface MemoryPlugin : OutputPlugin {
    fun recall(session: PluginSession, facts: List<Fact>, query: String): List<Fact>
    /** 根据本次实际提供的旧记录补充写入格式。 */
    fun writeHint(facts: List<Fact>): String = ""
    fun changes(data: JsonObject, visible: Set<String>): List<Change>
    val decision: OutputField
}

interface PluginStorage {
    val cache: PluginCache?
    fun get(key: String): String?
    fun put(key: String, value: String)
}
