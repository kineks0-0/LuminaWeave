package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

object LongTermMemory : MemoryPlugin {
    override val id = "luminaweave.memory"
    override val name = "长期记忆"
    override val canReadMemory = true
    override val decision = OutputField(
        "新剧情是否新增或改变了后续要用的事实、约定、地点、物品或关系，或留下值得重提的具体经历？若只有复述、寒暄或未采纳的提议，判否。",
        buildJsonObject { put("extract", false) }, structure = "输出 JSON 对象，肯定时 extract 为 true，否则为 false。")

    override fun fields() = listOf(memoryField(null))
    override fun fields(session: PluginSession, input: String) = listOf(memoryField(session))

    private fun memoryField(session: PluginSession?): OutputField {
        val inventoryMapped = session?.inventoryMapped == true
        val location = if (session?.locationMapped == true) "当前位置由变量管理" else "实际抵达才更新 我/当前位置，content 填地点名"
        val item = if (inventoryMapped) "item(name,description) 只写物品身份、特征和用途，持有、数量和状态由变量管理。"
            else "item(name,owner,status,quantity,description) 转手改原物，数量写现值。owner 填「我」或人名，「我」指玩家。"
        val rules = """
            先核对已有记录，只记后续有用的新事实、变化或难忘经历。提议不等于达成，传闻标来源，复述不重记。
            op 用 add，已有用 update，误记才 delete。后两者只用所给 id。同名未必同物。
            普通记忆用 path、content，路径以 / 分层，改写保留有效条件。表格用 table、fields，只填变化的单值，未知省略，null 清空。
            place(name,area,traits) 复用已有地点，traits 只记固定特征。$location。
            event(time,place,people,summary) 一事一行，写人物、物件、动作和结果。people 用字符串，place 用地点 ID 或本批先建的唯一地名。
            $item
            增列附 columns 如 [{"id":"heal","label":"恢复","type":"number","unit":"HP"}]，在 fields 中填值。
        """.trimIndent()
        val transfer = if (inventoryMapped) "" else "物品实际交付后才改持有人，数量写结算后的总数。"
        val detail = """
            只分析给出的新剧情，按时间顺序核对同一人、物、约定。原有状态和参考片段用于辨认，不把旧事再执行一次。
            先处理变化。改期保留对象、地点、条件。明确履行或取消就更新结果。沉默、到期或离场不代表已完成。$transfer
            再选择经历。保留以后能让人认出那一次的称呼、动作、物件、关键短句和后果。连续动作合为一件，另一次相似经历分开。时间不明不补，单次行为不推断为习惯，单方好意不推断为互相爱慕。
            区分谁知道什么。听说、误信、亲历分别写明。只在新信息足以纠正既有记录时改写。批内同一新对象合并为一条最终状态，重要转折写事件，不为本批新增行猜 ID。
        """.trimIndent()
        val extra = listOf("place", "event", "item").mapNotNull { id ->
            val columns = session?.table(id)?.columns?.filter { it.id.startsWith("x_") }.orEmpty()
            if (columns.isEmpty()) null else "$id " + columns.joinToString { "${it.id}=${it.label}${it.unit}" }
        }
        val columns = if (extra.isEmpty()) "" else "\n复用扩展列 " + extra.joinToString("，")
        return OutputField(
            instruction = rules + columns,
            independentInstruction = "$rules\n$detail$columns",
            structure = """输出 JSON 对象，operations 为操作数组，无变化输出 {"operations":[]}。""",
            example = buildJsonObject {
                putJsonArray("operations") {
                    addJsonObject {
                        put("op", "add")
                        put("path", "约定")
                        put("content", "约好周六看烟花")
                    }
                }
            })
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
