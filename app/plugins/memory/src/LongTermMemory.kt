package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

object LongTermMemory : MemoryPlugin {
    override val id = "luminaweave.memory"
    override val name = "长期记忆"
    override val canReadMemory = true
    override val decision = OutputField("有场所、物品、关系或重要事件需要长期记录或修正时 extract 为 true，否则为 false。",
        buildJsonObject { put("extract", false) }, structure = "输出一个 JSON 对象，extract 为布尔值。")

    override fun fields() = listOf(OutputField(
        "仅据新剧情更新。op 用 add、update 或 delete，后两者给已有 id。path 可分层。同名不等于同一物。普通记忆填 content；表格填 table 和 fields，缺省保留，null 清空。转场才更新 我/当前位置，填地点名。place(name,area,traits) 复用，event(time,place,people,summary) 每件要事一行，place 填地点 ID，新地点先新增再填本批唯一地点名。item(name,owner,status,quantity,description) 持有者用我或人名。新属性可附 columns 如 [{\"id\":\"heal\",\"label\":\"使用后恢复\",\"type\":\"number\",\"unit\":\"HP\"}]。",
        buildJsonObject { putJsonArray("operations") { addJsonObject { put("op", "add"); put("content", "约好周六看烟花") } } },
        structure = "输出一个 JSON 对象，operations 是记忆操作数组，无变化时返回空数组。"))

    override fun fields(session: PluginSession, input: String): List<OutputField> {
        val extra = listOf("place", "event", "item").mapNotNull { id ->
            val columns = session.table(id)?.columns?.filter { it.id.startsWith("x_") }.orEmpty()
            if (columns.isEmpty()) null else "$id " + columns.joinToString { "${it.id}=${it.label}${it.unit}" }
        }
        if (extra.isEmpty()) return fields()
        val field = fields().single()
        return listOf(field.copy(instruction = field.instruction + "复用扩展列 " + extra.joinToString("，")))
    }

    override fun recall(session: PluginSession, facts: List<Fact>, query: String): List<Fact> {
        val terms = query.windowed(2).filter { it.all(Char::isLetterOrDigit) }.distinct()
        val places = facts.filter { it.table == "place" && it.fields["name"]?.let(query::contains) == true }
            .mapTo(mutableSetOf()) { it.id }
        val scored = facts.asReversed().map { fact ->
            val matches = terms.count { it in fact.path || it in fact.content }
            val local = fact.table == "event" && fact.fields["place"] in places
            fact to (matches + if (local) 1 else 0)
        }
        val related = scored.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        val recent = facts.asReversed().filter { it.table != "event" }.take(4)
        return (related + recent).distinctBy { it.id }.take(24)
    }

    override fun receive(field: OutputField, data: JsonObject) = data.takeIf { it["operations"] is JsonArray }

    override fun changes(data: JsonObject, visible: Set<String>) =
        (data["operations"] as? JsonArray).orEmpty().mapNotNull { element ->
            val op = element as? JsonObject ?: return@mapNotNull null
            fun text(name: String) = (op[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
            val id = text("id")?.takeIf { it in visible }
            val action = text("op")
            if (action == "delete") return@mapNotNull id?.let { Change(it, null) }
            if (action != "add" && (action != "update" || id == null)) return@mapNotNull null
            val path = (op["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val fields = (op["fields"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                if (value is JsonPrimitive) key to value.contentOrNull?.trim() else null
            }.toMap()
            val columns = (op["columns"] as? JsonArray).orEmpty().mapNotNull column@{ value ->
                val column = value as? JsonObject ?: return@column null
                fun key(name: String) = (column[name] as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null }
                MemoryColumn(key("id") ?: return@column null, key("label") ?: return@column null,
                    key("type") ?: "text", key("unit").orEmpty())
            }
            val content = text("content")
            if (content == null && fields.isEmpty() && path == null) return@mapNotNull null
            Change(id.takeIf { action == "update" }, content, path, text("table"), fields, columns)
        }
}
