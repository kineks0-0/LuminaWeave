package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import io.github.kineks0_0.luminaweave.domain.plugin.web.tavernModule
import kotlinx.serialization.json.*

internal interface TavernItem {
    val id: String
    val name: String
    val enabled: Boolean
    val parents: List<TavernFolder>
    val preset: Boolean
    fun key(presetId: String) = if (preset) "${TavernCompatibility.id}:preset:$presetId:$id"
        else "${TavernCompatibility.id}:script:$id"
}

internal data class TavernFolder(
    override val id: String, override val name: String, override val enabled: Boolean,
    override val parents: List<TavernFolder>, override val preset: Boolean = false
) : TavernItem

internal data class TavernScript(
    override val id: String, override val name: String, val code: String, override val enabled: Boolean, val data: JsonObject? = null,
    val buttons: JsonArray? = null, val info: String = "",
    override val parents: List<TavernFolder> = emptyList(), val sharedBrowser: Boolean = false, val buttonsHidden: Boolean = false,
    override val preset: Boolean = false
) : TavernItem {
    val browser by lazy {
        sharedBrowser || usesBrowser.containsMatchIn(code) || module.findAll(code).any { tavernModule(it.groupValues[1]) in browserModules }
    }

    private companion object {
        val usesBrowser = Regex("""\b(?:document|parent|HTMLElement|jQuery|Vue|MutationObserver|fetch|localStorage|setTimeout|setInterval|playAudio|pauseAudio|getAudioList|appendAudioList|replaceAudioList|getCurrentAudio|getAudioSettings|setAudioSettings|retrieveDisplayedMessage|refreshOneMessage)\b|\$\s*\(\s*window|\$\s*\(\s*['"`]""")
        val browserModules = setOf(null, "jquery", "vue")
        val module = Regex("""(?:\bfrom\s*|\bimport\s*\(?\s*)['"](https?://[^'"]+|vue|jquery)['"]""")
    }
}

internal data class TavernHelper(
    val items: List<TavernItem>, val variables: JsonObject?, val trees: JsonArray = JsonArray(emptyList())
) {
    val scripts = items.filterIsInstance<TavernScript>()
}

private val codeFence = Regex("""^`{3}(?:javascript|js|mjs)?\s*\n([\s\S]*?)\n`{3}$""", RegexOption.IGNORE_CASE)

internal fun readTavernHelper(original: String?, preset: Boolean = false): TavernHelper {
    if (original == null || ("tavern_helper" !in original && "TavernHelper_" !in original)) {
        return TavernHelper(emptyList(), null)
    }
    val root = Json.parseToJsonElement(original.removePrefix("\uFEFF")).jsonObject
    val data = if (preset) root else root["data"] as? JsonObject ?: root
    val extensions = data["extensions"] as? JsonObject ?: return TavernHelper(emptyList(), null)
    val helper = extensions["tavern_helper"]
    val hasHelper = helper is JsonObject || helper is JsonArray
    fun field(key: String) = when (helper) {
        is JsonObject -> helper[key]
        is JsonArray -> helper.firstOrNull { (it as? JsonArray)?.firstOrNull() == JsonPrimitive(key) }
            ?.jsonArray?.getOrNull(1)
        else -> null
    }
    val rawScripts = if (hasHelper) field("scripts") else extensions["TavernHelper_scripts"]
    val rawVariables = if (hasHelper) field("variables") else extensions["TavernHelper_characterScriptVariables"]
    val items = mutableListOf<TavernItem>()
    fun collect(list: JsonElement?, parents: List<TavernFolder>): JsonArray = buildJsonArray {
        for (entry in (list as? JsonArray).orEmpty()) {
            val raw = entry as? JsonObject ?: continue
            val item = raw["value"] as? JsonObject ?: raw
            fun field(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
            val legacy = item["value"] as? JsonArray
            val children = item["scripts"] as? JsonArray ?: legacy
            val folder = children != null || field("type") == "folder"
            val id = field("id")?.ifBlank { null } ?: "script-${items.size}"
            val name = field("name")?.ifBlank { null } ?: if (folder) "脚本目录" else "脚本 ${items.size + 1}"
            val enabled = field("enabled")?.toBooleanStrictOrNull() ?: (legacy != null)
            val node = item.toMutableMap()
            node.remove("value")
            node["type"] = JsonPrimitive(if (folder) "folder" else "script")
            node["id"] = JsonPrimitive(id)
            node["name"] = JsonPrimitive(name)
            node["enabled"] = JsonPrimitive(enabled)
            if (folder) {
                val group = TavernFolder(id, name, enabled, parents, preset)
                items.add(group)
                node["scripts"] = collect(children, parents + group)
            } else {
                val code = field("content")?.takeIf { it.isNotBlank() } ?: continue
                val button = item["button"] as? JsonObject ?: buildJsonObject {
                    put("enabled", true)
                    put("buttons", item["buttons"] as? JsonArray ?: JsonArray(emptyList()))
                }
                node.remove("buttons")
                node["button"] = button
                val source = codeFence.matchEntire(code.trim())?.groupValues?.get(1) ?: code
                items.add(TavernScript(id, name, source, enabled, item["data"] as? JsonObject,
                    button.takeUnless { it["enabled"] == JsonPrimitive(false) }?.get("buttons") as? JsonArray,
                    field("info").orEmpty(), parents, buttonsHidden = button["enabled"] == JsonPrimitive(false), preset = preset))
            }
            add(JsonObject(node))
        }
    }
    val trees = collect(rawScripts, emptyList())
    return TavernHelper(items, rawVariables as? JsonObject, trees)
}

internal fun JsonObject.withTavernTrees(trees: JsonArray, variables: JsonObject? = null): JsonObject {
    val extensions = this["extensions"] as? JsonObject ?: JsonObject(emptyMap())
    val helper = when (val raw = extensions["tavern_helper"]) {
        is JsonObject -> raw
        is JsonArray -> buildJsonObject {
            for (entry in raw.filterIsInstance<JsonArray>()) if (entry.size == 2) put(entry[0].jsonPrimitive.content, entry[1])
        }
        else -> buildJsonObject { extensions["TavernHelper_characterScriptVariables"]?.let { put("variables", it) } }
    }
    val updated = buildJsonObject {
        for ((key, value) in helper) put(key, value)
        put("scripts", trees)
        variables?.let { put("variables", it) }
    }
    val next = extensions - "TavernHelper_scripts" - "TavernHelper_characterScriptVariables" + ("tavern_helper" to updated)
    return JsonObject(this + ("extensions" to JsonObject(next)))
}

internal fun JsonArray.renameScripts(ids: Map<String, String>): JsonArray {
    if (ids.isEmpty()) return this
    return JsonArray(map { value ->
        val node = value.jsonObject
        val children = node["scripts"] as? JsonArray
        val alias = ids[node["id"]?.jsonPrimitive?.content]
        when {
            children != null -> JsonObject(node + ("scripts" to children.renameScripts(ids)))
            alias != null -> JsonObject(node + ("id" to JsonPrimitive(alias)))
            else -> node
        }
    })
}

internal fun JsonArray.forScriptExport(owner: String, scopes: Map<String, JsonObject>): JsonArray = buildJsonArray {
    for (node in this@forScriptExport) {
        val item = node.jsonObject
        val children = item["scripts"] as? JsonArray
        if (children != null) {
            add(JsonObject(item + ("scripts" to children.forScriptExport(owner, scopes))))
            continue
        }
        val id = item.getValue("id").jsonPrimitive.content
        val options = item["export_with"] as? JsonObject
        val fields = item.toMutableMap()
        if (options?.get("data") == JsonPrimitive(false)) fields["data"] = JsonObject(emptyMap())
        else scopes["script:$owner:$id"]?.let { fields["data"] = it }
        val buttons = if (options?.get("button") == JsonPrimitive(false)) JsonArray(emptyList())
            else scopes["buttons:$owner"]?.get(id)
        if (buttons != null) fields["button"] = JsonObject(item.getValue("button").jsonObject + ("buttons" to buttons))
        add(JsonObject(fields))
    }
}
