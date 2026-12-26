package io.github.kineks0_0.luminaweave.domain.character

import kotlinx.serialization.json.*

private const val InventoryKey = "luminaweave_inventory"

private fun String?.card(): JsonObject = if (isNullOrBlank()) JsonObject(emptyMap())
    else Json.parseToJsonElement(removePrefix("\uFEFF")).jsonObject

internal fun inventoryPath(original: String?): List<String> {
    val card = original.card()
    val fields = card["data"] as? JsonObject ?: card
    val mapping = (fields["extensions"] as? JsonObject)?.get(InventoryKey) as? JsonArray
    return mapping.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
}

internal fun Role.withInventoryPath(path: List<String>): Role {
    if (inventoryPath == path) return this
    val card = originalJson.card()
    val fields = card["data"] as? JsonObject ?: card
    val extensions = (fields["extensions"] as? JsonObject).orEmpty().toMutableMap()
    if (path.isEmpty()) extensions.remove(InventoryKey) else extensions[InventoryKey] = JsonArray(path.map(::JsonPrimitive))
    val result = JsonObject(fields + ("extensions" to JsonObject(extensions)))
    return copy(originalJson = if (fields === card) result.toString() else JsonObject(card + ("data" to result)).toString())
}
