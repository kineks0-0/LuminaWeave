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
        val location = if (session?.locationMapped == true) "当前位置由变量管理" else "另用普通记忆 我/当前位置 只填实际所在地"
        val item = if (inventoryMapped) "item(name,description) 只写物品身份、特征和用途，持有、数量和状态由变量管理。"
            else "物品 item(name,owner,status,quantity,description) 实际转手才改 owner（我或人名），剩余总数只写 quantity，不编用途。"
        val rules = """
            只记明确的新事实和变化。提议、沉默不算同意，复述不重记。区分亲历、传闻、误信和知情人，不猜动机、关系或细节。
            按时间合并同一事项，只写最终状态。更新现状，保留往事，重要转折另记事件。
            普通记忆 path 用主体/主题，同一路径可有多条。content 独立成句。约定改期保留人物、地点、条件，兑现或取消写明结果。
            下列三类必须用 table，勿写成路径。fields 只填变化的单值，省略保留，null 清空。
            场所 place(name,area,traits) 复用同地，只记固定特征。$location。
            经历 event(time,place,people,summary) 合并连续动作，保留独特称呼、原话和结果。people 用字符串，place 用场所 ID 或本批先建的地名。
            $item
            增列附 columns 如 [{"id":"cost","label":"价格","type":"number","unit":"元"}]。
            新增用 add，误记才 delete。
        """.trimIndent()
        val extra = listOf("place", "event", "item").mapNotNull { id ->
            val columns = session?.table(id)?.columns?.filter { it.id.startsWith("x_") }.orEmpty()
            if (columns.isEmpty()) null else "$id " + columns.joinToString { "${it.id}=${it.label}${it.unit}" }
        }
        val columns = if (extra.isEmpty()) "" else "\n复用扩展列 " + extra.joinToString("，")
        return OutputField(
            instruction = rules + columns,
            structure = """JSON 对象，operations 为操作数组，无变化填 {"operations":[]}。""",
            example = buildJsonObject {
                putJsonArray("operations") {
                    addJsonObject {
                        put("op", "add")
                        put("path", "我与小林/约定")
                        put("content", "我和小林约好周五去看展")
                    }
                    addJsonObject {
                        put("op", "add")
                        put("table", "item")
                        putJsonObject("fields") {
                            put("name", "展票")
                            if (!inventoryMapped) put("owner", "我")
                        }
                    }
                }
            })
    }

    override fun writeHint(facts: List<Fact>): String {
        if (facts.isEmpty()) return "当前没有旧记忆，所有操作只能用 add。"
        val examples = listOfNotNull(
            facts.firstOrNull { it.table == null }?.let { """普通记忆 {"op":"update","id":"${it.id}","content":"新全文"}""" },
            facts.firstOrNull { it.table != null }?.let {
                val field = if (it.table == "event") "summary" else "name"
                """表格 {"op":"update","id":"${it.id}","fields":{"$field":"新值"}}"""
            })
        val quantity = if (facts.any { it.table == "item" && "quantity" in it.fields })
            "复述不重复扣减，数量按原文明示的余量。" else ""
        return "只更新剧情明确改变的记录，未变不输出。update 用 id，不用 path。${examples.joinToString("，")}。$quantity"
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
