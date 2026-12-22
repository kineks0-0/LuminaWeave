package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

object LongTermMemory : MemoryPlugin {
    override val id = "luminaweave.memory"
    override val name = "长期记忆"
    override val decision = OutputField("本轮有值得长期保存或修正的事实、关系或事件时 extract 为 true，否则为 false。",
        buildJsonObject { put("extract", false) })

    override fun fields() = listOf(OutputField(
        "仅记录有依据的长期事实、关系和关键事件。operations 无变化时为空数组。新增用 add 和 content，修改用 update、已有 id 和完整 content，遗忘用 delete 和已有 id。不要重复已有事实。",
        buildJsonObject { putJsonArray("operations") { addJsonObject { put("op", "add"); put("content", "约好周六看烟花") } } }))

    override fun recall(session: PluginSession, facts: List<Fact>, query: String): List<Fact> {
        val terms = query.windowed(2).filter { it.all(Char::isLetterOrDigit) }.distinct()
        return facts.asReversed().sortedByDescending { fact -> terms.count { it in fact.content } }.take(24)
    }

    override fun receive(field: OutputField, data: JsonObject) = data.takeIf { it["operations"] is JsonArray }

    override fun changes(data: JsonObject, visible: Set<String>) =
        (data["operations"] as? JsonArray).orEmpty().mapNotNull { element ->
            val op = element as? JsonObject ?: return@mapNotNull null
            fun text(name: String) = (op[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
            val id = text("id")?.takeIf { it in visible }
            val content = text("content")
            when (text("op")) {
                "add" -> content?.let { Change(null, it) }
                "update" -> if (id != null && content != null) Change(id, content) else null
                "delete" -> id?.let { Change(it, null) }
                else -> null
            }
        }
}
