package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import kotlinx.serialization.json.*

internal val inventoryFields = setOf("owner", "quantity", "status")

internal data class InventoryItem(val id: String, val name: String, val quantity: String?, val description: String)
internal data class Inventory(val items: List<InventoryItem>, val mapped: Boolean)

internal fun Branch.variable(at: Int, path: List<String>): JsonElement? {
    var value: JsonElement? = tavernFrames.stat(messages.getOrNull(at - 1))
    for (key in path) value = (value as? JsonObject)?.get(key)
    return value
}

internal fun NativeHost.inventory(
    chat: Conversation, branch: Branch = chat.active, at: Int = if (branch == chat.active) chat.messages.size else branch.messages.size
): Inventory? {
    val mapping = chat.role.inventoryPath
    if (mapping.isNotEmpty()) {
        return Inventory(branch.variable(at, mapping).items(), mapped = true)
    }
    if (provider(chat) == null) return null
    val position = log(chat).position(chat, branch, at)
    val rows = position.entries.filter { it.fact.table == "item" }
    if (rows.isEmpty()) return null
    val user = chat.library.name(chat.library.persona(chat, position.path, branch))
    val items = rows.mapNotNull { row ->
        val fact = row.fact
        val fields = fact.fields
        val owner = fields["owner"] ?: return@mapNotNull null
        if (owner != "我" && owner != "玩家" && owner != user) return@mapNotNull null
        if (fields["status"] in setOf("失去", "已交出", "已消耗", "已丢弃", "耗尽")) return@mapNotNull null
        val count = fields["quantity"]
        if (count != null && count.toDouble() <= 0) return@mapNotNull null
        InventoryItem(fact.id, fields["name"] ?: return@mapNotNull null, count, fields["description"].orEmpty())
    }
    return Inventory(items, mapped = false)
}

private fun JsonElement?.items(): List<InventoryItem> {
    fun item(key: String?, value: JsonElement, id: String): InventoryItem? {
        val data = value as? JsonObject
        fun text(key: String) = (data?.get(key) as? JsonPrimitive)?.contentOrNull
        val primitive = (value as? JsonPrimitive)?.contentOrNull
        val name = text("name") ?: text("名称") ?: key ?: primitive ?: return null
        val count = text("quantity") ?: text("数量") ?: primitive?.takeIf { key != null && it.toDoubleOrNull() != null }
        if (count?.toDoubleOrNull()?.let { it <= 0 } == true || value == JsonNull) return null
        return InventoryItem(id, name, count, text("description") ?: text("说明").orEmpty())
    }
    return when (this) {
        is JsonObject -> entries.mapNotNull { (key, value) -> item(key, value, key) }
        is JsonArray -> mapIndexedNotNull { i, value -> item(null, value, i.toString()) }
        else -> emptyList()
    }
}
