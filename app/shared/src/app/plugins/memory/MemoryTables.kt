package io.github.kineks0_0.luminaweave.app.plugins.memory

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

internal data class MemorySchema(
    val id: String, val label: String, val description: String, val columns: List<MemoryColumn>
) {
    fun describe(fields: Map<String, String>): String = columns.mapNotNull { column ->
        fields[column.id]?.let { value ->
            if (column.id == "name" || column.id == description) value else "${column.label} $value${column.unit}"
        }
    }.joinToString(" · ")

    /** 模型提交的临时列名只在本次操作内使用。后续记录沿用同一分支已登记的标识。 */
    fun resolve(change: Change, sequence: Int): Change {
        val fields = mutableMapOf<String, String?>()
        change.content?.let { fields[description] = it }
        val additions = mutableListOf<MemoryColumn>()
        val aliases = mutableMapOf<String, MemoryColumn>()
        for (spec in change.columns) {
            if (spec.id !in change.fields || spec.type !in setOf("text", "number")) continue
            if (columns.any { it.id == spec.id }) continue
            val existing = (columns + additions).firstOrNull { it.label == spec.label }
            if (existing != null) {
                if (existing.id.startsWith("x_") && existing.type == spec.type && existing.unit == spec.unit)
                    aliases[spec.id] = existing
            } else {
                val column = spec.copy(id = "x_${sequence}_${additions.size}")
                additions.add(column)
                aliases[spec.id] = column
            }
        }
        for ((key, value) in change.fields) {
            val column = columns.firstOrNull { it.id == key } ?: aliases[key] ?: continue
            val text = value?.trim()?.ifEmpty { null }
            if (column.type == "number" && text != null && text.toDoubleOrNull()?.isFinite() != true) continue
            fields[column.id] = text
        }
        return change.copy(table = id, fields = fields, columns = additions.filter { fields[it.id] != null })
    }
}

internal val memorySchemas = listOf(
    MemorySchema("place", "场所", "traits", listOf(
        MemoryColumn("name", "名称"), MemoryColumn("area", "所在区域"), MemoryColumn("traits", "固定特征")
    )),
    MemorySchema("event", "事件总结", "summary", listOf(
        MemoryColumn("time", "剧情时间"), MemoryColumn("place", "场所", "reference"),
        MemoryColumn("people", "参与者"), MemoryColumn("summary", "经过与结果")
    )),
    MemorySchema("item", "物品", "description", listOf(
        MemoryColumn("name", "名称"), MemoryColumn("owner", "持有者"), MemoryColumn("status", "持有状态"),
        MemoryColumn("quantity", "数量", "number"), MemoryColumn("description", "说明")
    ))
).associateBy { it.id }

internal fun Change.writeDetails(data: JsonObjectBuilder) = with(data) {
    if (path != null) put("path", path)
    if (table != null) put("table", table)
    if (fields.isNotEmpty()) putJsonObject("fields") { fields.forEach { (id, value) -> put(id, value) } }
    if (columns.isNotEmpty()) putJsonArray("columns") {
        for (column in columns) addJsonObject {
            put("id", column.id)
            put("label", column.label)
            put("type", column.type)
            put("unit", column.unit)
        }
    }
}

internal fun readChange(id: String, content: String, data: JsonObject?): Change {
    val fields = data?.get("fields")?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.contentOrNull }
    val columns = data?.get("columns")?.jsonArray.orEmpty().map { item ->
        val column = item.jsonObject
        fun text(key: String) = column.getValue(key).jsonPrimitive.content
        MemoryColumn(text("id"), text("label"), text("type"), text("unit"))
    }
    return Change(id, content.ifEmpty { null }, data?.get("path")?.jsonPrimitive?.content,
        data?.get("table")?.jsonPrimitive?.content, fields, columns)
}

internal fun Change.applyTo(
    previous: Fact?, factId: String, message: Int, time: Long, schemas: MutableMap<String, MemorySchema>
): Fact {
    val path = path ?: previous?.path.orEmpty()
    val schema = schemas[table] ?: return Fact(factId, content ?: previous?.content.orEmpty(), message, time, path)
    val updated = if (columns.isEmpty()) schema else schema.copy(columns = schema.columns + columns)
    schemas[schema.id] = updated
    val values = previous?.fields.orEmpty().toMutableMap()
    for ((key, value) in fields) if (value == null) values.remove(key) else values[key] = value
    return Fact(factId, updated.describe(values), message, time, path, schema.id, values)
}
