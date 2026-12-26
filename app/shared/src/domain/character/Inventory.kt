package io.github.kineks0_0.luminaweave.domain.character

import kotlinx.serialization.json.*

private const val InventoryKey = "luminaweave_inventory"
private const val LocationKey = "luminaweave_location"

private fun String?.card(): JsonObject = if (isNullOrBlank()) JsonObject(emptyMap())
    else Json.parseToJsonElement(removePrefix("\uFEFF")).jsonObject

internal fun inventoryPath(original: String?) = variablePath(original, InventoryKey)
internal fun locationPath(original: String?) = variablePath(original, LocationKey)

private fun variablePath(original: String?, key: String): List<String> {
    val card = original.card()
    val fields = card["data"] as? JsonObject ?: card
    val mapping = (fields["extensions"] as? JsonObject)?.get(key) as? JsonArray
    return mapping.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
}

internal fun Role.withInventoryPath(path: List<String>) = withVariablePath(InventoryKey, path)
internal fun Role.withLocationPath(path: List<String>) = withVariablePath(LocationKey, path)

private fun Role.withVariablePath(key: String, path: List<String>): Role {
    if (variablePath(originalJson, key) == path) return this
    val card = originalJson.card()
    val fields = card["data"] as? JsonObject ?: card
    val extensions = (fields["extensions"] as? JsonObject).orEmpty().toMutableMap()
    if (path.isEmpty()) extensions.remove(key) else extensions[key] = JsonArray(path.map(::JsonPrimitive))
    val result = JsonObject(fields + ("extensions" to JsonObject(extensions)))
    return copy(originalJson = if (fields === card) result.toString() else JsonObject(card + ("data" to result)).toString())
}
