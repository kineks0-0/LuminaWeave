package io.github.kineks0_0.luminaweave.app.plugins.memory

import io.github.kineks0_0.luminaweave.app.plugins.NativeHost
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import io.github.kineks0_0.luminaweave.sdk.Fact
import kotlinx.serialization.json.*

internal val inventoryFields = setOf("owner", "quantity", "status")
private val unavailable = setOf("失去", "已交出", "已转交", "已消耗", "已丢弃", "耗尽", "已耗尽")

internal data class InventoryItem(val id: String, val name: String, val quantity: String?, val description: String)
internal data class Inventory(val items: List<InventoryItem>, val mapped: Boolean, val paused: Boolean = false)

internal val Fact.itemOwner: String?
    get() {
        if (table != "item" || "name" !in fields || fields["status"] in unavailable) return null
        if (fields["quantity"]?.toDoubleOrNull()?.let { it <= 0 } == true) return null
        return fields["owner"]
    }

internal fun Branch.variable(at: Int, path: List<String>): JsonElement? {
    var value: JsonElement? = tavernFrames.stat(messages.getOrNull(at - 1))
    for (key in path) value = (value as? JsonObject)?.get(key)
    return value
}

internal fun NativeHost.inventory(
    chat: Conversation, branch: Branch = chat.active, at: Int = if (branch == chat.active) chat.messages.size else branch.messages.size
): Inventory? {
    val mapped = chat.role.inventoryPath.takeIf { it.isNotEmpty() }?.let {
        Inventory(branch.variable(at, it).items(), mapped = true)
    }
    if (mapped?.items?.isEmpty() == true) return mapped
    val provider = provider(chat) ?: return mapped
    val position = log(chat).position(chat, branch, at)
    val rows = position.entries.filter { it.fact.table == "item" }
    if (rows.isEmpty()) return mapped
    fun description(fact: Fact, cardText: String = ""): String {
        val fields = fact.fields - inventoryFields - "name"
        return position.schemas.getValue("item").describe(if (cardText.isBlank()) fields else fields + ("description" to cardText))
    }
    if (mapped != null) {
        // 同名物品无法确定对应关系，清单里的持有和数量始终以变量为准。
        val records = rows.groupBy { it.fact.fields["name"] }
        val counts = mapped.items.groupingBy { it.name }.eachCount()
        return mapped.copy(items = mapped.items.map { item ->
            val record = records[item.name]?.singleOrNull()
            if (record == null || counts[item.name] != 1) item
            else item.copy(description = description(record.fact, item.description))
        })
    }
    val user = chat.library.name(chat.library.persona(chat, position.path, branch))
    fun player(owner: String) = owner == "我" || owner == "玩家" || owner == user
    if (rows.none { it.itemOwners.any(::player) }) return null
    val items = rows.mapNotNull { row ->
        val fact = row.fact
        if (fact.itemOwner?.let(::player) != true) return@mapNotNull null
        val quantity = fact.fields["quantity"]?.takeIf { it.toDoubleOrNull()?.isFinite() == true }
        InventoryItem(fact.id, fact.fields.getValue("name"), quantity, description(fact))
    }
    val paused = mode(provider.id, chat.preset.id) == OutputMode.Off ||
        chat.library.settingsFor(chat.preset).blocks.any { it.type == BlockType.Format && !it.enabled }
    return Inventory(items, mapped = false, paused = paused)
}

private fun JsonElement?.items(): List<InventoryItem> {
    fun item(key: String?, value: JsonElement, id: String): InventoryItem? {
        val data = value as? JsonObject
        fun text(key: String) = (data?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val primitive = value as? JsonPrimitive
        val name = text("name") ?: text("名称") ?: key ?: primitive?.takeIf { it.isString }?.content ?: return null
        val count = text("quantity") ?: text("数量") ?: primitive?.contentOrNull?.takeIf { key != null && it.toDoubleOrNull() != null }
        if (name.isBlank() || count?.toDoubleOrNull()?.let { it <= 0 } == true || value == JsonNull || value == JsonPrimitive(false)) return null
        return InventoryItem(id, name, count, text("description") ?: text("说明").orEmpty())
    }
    return when (this) {
        is JsonObject -> entries.mapNotNull { (key, value) -> item(key, value, key) }
        is JsonArray -> mapIndexedNotNull { i, value -> item(null, value, i.toString()) }
        else -> emptyList()
    }
}
