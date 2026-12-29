package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import kotlinx.serialization.json.*

private val positions = mapOf(
    BookPosition.BeforeCharacter to "before_character_definition",
    BookPosition.AfterCharacter to "after_character_definition",
    BookPosition.AtDepth to "at_depth", BookPosition.Outlet to "outlet"
)
private val conditions = mapOf(
    KeyCondition.AnyOf to "and_any", KeyCondition.AllOf to "and_all",
    KeyCondition.NotAll to "not_all", KeyCondition.NoneOf to "not_any"
)

internal fun WorldBook.tavernEntries() = buildJsonArray {
    for ((i, entry) in entries.withIndex()) addJsonObject {
        val rules = entry.rules
        put("uid", rules.originalIndex ?: i)
        put("name", entry.title)
        put("content", entry.text)
        put("enabled", entry.enabled && entry.unsupported == null)
        putJsonObject("strategy") {
            put("type", if (entry.constant) "constant" else "selective")
            putJsonArray("keys") { entry.keys.forEach { add(it) } }
            putJsonObject("keys_secondary") {
                put("logic", conditions.getValue(entry.condition))
                putJsonArray("keys") { entry.secondaryKeys.forEach { add(it) } }
            }
            put("scan_depth", entry.scanDepth?.let(::JsonPrimitive) ?: JsonPrimitive("same_as_global"))
        }
        putJsonObject("position") {
            put("type", positions[entry.position] ?: "before_character_definition")
            put("role", rules.role.wire)
            put("depth", rules.depth)
            put("order", entry.insertionOrder ?: 100.0)
        }
        put("probability", rules.probability)
        if (entry.caseSensitive) put("caseSensitive", true)
        if (rules.whole) put("matchWholeWords", true)
        if (rules.group.isNotEmpty()) put("group", rules.group)
        if (rules.priority) put("groupOverride", true)
        if (rules.weight != 100) put("groupWeight", rules.weight)
        if (rules.outlet.isNotEmpty()) put("outletName", rules.outlet)
        putJsonObject("recursion") {
            put("prevent_incoming", rules.excludeRecursion)
            put("prevent_outgoing", rules.preventRecursion)
            put("delay_until", if (rules.recursionOnly) 1 else null)
        }
        putJsonObject("effect") {
            put("sticky", rules.sticky.takeIf { it > 0 })
            put("cooldown", rules.cooldown.takeIf { it > 0 })
            put("delay", rules.delay.takeIf { it > 0 })
        }
    }
}

// 只覆盖当前分支的关联书，保留原条目中助手接口未暴露的匹配规则。
internal fun WorldBook.withTavernEntries(rows: JsonArray?): WorldBook {
    if (rows == null) return this
    val originals = entries.withIndex().associate { (i, entry) -> (entry.rules.originalIndex ?: i) to entry }
    return copy(entries = rows.map { element ->
        val row = element.jsonObject
        val uid = row.getValue("uid").jsonPrimitive.int
        val original = originals[uid] ?: WorldEntry()
        val strategy = row.getValue("strategy").jsonObject
        val secondary = strategy.getValue("keys_secondary").jsonObject
        val position = row.getValue("position").jsonObject
        val recursion = row.getValue("recursion").jsonObject
        val effect = row.getValue("effect").jsonObject
        val placement = positions.entries.firstOrNull { it.value == position["type"]?.jsonPrimitive?.content }?.key
        original.copy(
            title = row.getValue("name").jsonPrimitive.content, text = row.getValue("content").jsonPrimitive.content,
            enabled = row["enabled"] == JsonPrimitive(true), constant = strategy["type"] == JsonPrimitive("constant"),
            keys = strategy.getValue("keys").jsonArray.map { it.jsonPrimitive.content },
            secondaryKeys = secondary.getValue("keys").jsonArray.map { it.jsonPrimitive.content },
            condition = conditions.entries.first { it.value == secondary.getValue("logic").jsonPrimitive.content }.key,
            caseSensitive = row["caseSensitive"]?.jsonPrimitive?.booleanOrNull ?: original.caseSensitive,
            scanDepth = strategy["scan_depth"]?.jsonPrimitive?.intOrNull,
            position = placement ?: original.position, insertionOrder = position["order"]?.jsonPrimitive?.doubleOrNull,
            rules = original.rules.copy(
                originalIndex = uid, depth = position.getValue("depth").jsonPrimitive.int,
                role = PromptRole.entries.first { it.wire == position.getValue("role").jsonPrimitive.content },
                probability = row.getValue("probability").jsonPrimitive.double,
                whole = row["matchWholeWords"]?.jsonPrimitive?.booleanOrNull ?: original.rules.whole,
                group = row["group"]?.jsonPrimitive?.contentOrNull ?: original.rules.group,
                priority = row["groupOverride"]?.jsonPrimitive?.booleanOrNull ?: original.rules.priority,
                weight = row["groupWeight"]?.jsonPrimitive?.intOrNull?.coerceAtLeast(0) ?: original.rules.weight,
                outlet = row["outletName"]?.jsonPrimitive?.contentOrNull ?: original.rules.outlet,
                excludeRecursion = recursion["prevent_incoming"] == JsonPrimitive(true),
                preventRecursion = recursion["prevent_outgoing"] == JsonPrimitive(true),
                recursionOnly = (recursion["delay_until"]?.jsonPrimitive?.intOrNull ?: 0) > 0,
                sticky = effect["sticky"]?.jsonPrimitive?.intOrNull ?: 0,
                cooldown = effect["cooldown"]?.jsonPrimitive?.intOrNull ?: 0,
                delay = effect["delay"]?.jsonPrimitive?.intOrNull ?: 0
            )
        )
    })
}
