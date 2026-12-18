package io.github.kineks0_0.luminaweave.domain.regex

import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal fun JsonObject.scriptList(): List<RegexScript> {
    val extensions = this["extensions"] as? JsonObject ?: this
    return (extensions["regex_scripts"] ?: extensions["regexScripts"]).scripts()
}

private fun JsonObject.bindingScripts(): List<RegexScript> {
    val binding = this["RegexBinding"] as? JsonObject ?: return emptyList()
    return (binding["regexes"] ?: binding["scripts"]).scripts()
}

internal fun String.bindingScripts(): List<RegexScript> =
    runCatching { Json.parseToJsonElement(this).jsonObject.bindingScripts() }.getOrDefault(emptyList())

internal fun JsonObject.presetScripts(): List<RegexScript> {
    val extensions = this["extensions"] as? JsonObject
    val sources = buildList {
        for (fields in listOfNotNull(extensions, this@presetScripts)) {
            add(fields["regex_scripts"].scripts())
            add(fields["regexScripts"].scripts())
        }
        (extensions?.get("SPreset") as? JsonObject)?.let { add(it.bindingScripts()) }
        add(bindingScripts())
        for (item in this@presetScripts["prompts"] as? JsonArray ?: emptyList()) {
            val row = item as? JsonObject ?: continue
            if (row["identifier"] == JsonPrimitive("SPresetSettings")) {
                (row["content"] as? JsonPrimitive)?.content?.let { add(it.bindingScripts()) }
            }
        }
    }
    // 同一套规则可能同时写在酒馆字段和 SPreset 中。无 ID 的规则只跨来源比较。
    val ids = mutableSetOf<String>()
    val previous = mutableSetOf<RegexScript>()
    return buildList {
        for (source in sources) {
            for (rule in source) {
                if (ids.add(rule.id) && rule.copy(id = "") !in previous) add(rule)
            }
            source.mapTo(previous) { it.copy(id = "") }
        }
    }
}

internal fun JsonElement?.scripts(): List<RegexScript> {
    val rows = when (this) {
        is JsonArray -> this
        is JsonObject -> listOf(this)
        else -> emptyList()
    }
    return rows.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        fun value(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull
        fun flag(key: String) = value(key) in listOf("true", "1")
        fun values(key: String) = (row[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: listOfNotNull(value(key))
        val find = value("findRegex") ?: value("find_regex") ?: return@mapNotNull null
        RegexScript(
            id = value("id")?.takeIf { it.isNotBlank() } ?: Uuid.random().toString(),
            name = value("scriptName") ?: value("name") ?: "未命名正则",
            find = find, replace = value("replaceString") ?: value("replace_string").orEmpty(),
            targets = values("placement").mapNotNull { it.toIntOrNull() },
            enabled = if ("disabled" in row) !flag("disabled") else "enabled" !in row || flag("enabled"),
            markdownOnly = flag("markdownOnly"), promptOnly = flag("promptOnly"),
            minDepth = value("minDepth")?.toIntOrNull(), maxDepth = value("maxDepth")?.toIntOrNull(),
            trim = values("trimStrings"), substitute = value("substituteRegex")?.toIntOrNull() ?: 0,
            runOnEdit = flag("runOnEdit")
        )
    }
}

internal fun List<RegexScript>.scriptsJson() = buildJsonArray {
    for (script in this@scriptsJson) addJsonObject {
        put("id", script.id)
        put("scriptName", script.name)
        put("findRegex", script.find)
        put("replaceString", script.replace)
        put("placement", JsonArray(script.targets.map(::JsonPrimitive)))
        put("disabled", !script.enabled)
        put("markdownOnly", script.markdownOnly)
        put("promptOnly", script.promptOnly)
        put("minDepth", script.minDepth)
        put("maxDepth", script.maxDepth)
        put("trimStrings", JsonArray(script.trim.map(::JsonPrimitive)))
        put("substituteRegex", script.substitute)
        put("runOnEdit", script.runOnEdit)
    }
}
