package io.github.kineks0_0.luminaweave.domain.plugin

import kotlinx.serialization.json.*

internal data class TavernScript(
    val id: String, val name: String, val code: String, val enabled: Boolean, val data: JsonObject? = null,
    val buttons: JsonArray? = null
) {
    val key get() = "${TavernCompatibility.id}:script:$id"
    val browser by lazy {
        usesBrowser.containsMatchIn(code) || module.findAll(code).any { !localLibrary.containsMatchIn(it.groupValues[1]) }
    }

    private companion object {
        val usesBrowser = Regex("""\b(?:document|HTMLElement|MutationObserver|fetch|localStorage|setTimeout|setInterval)\b|\$\s*\(\s*['"`]""")
        val module = Regex("""(?:\bfrom\s*|\bimport\s*\(?\s*)['"](https?://[^'"]+)""")
        val localLibrary = Regex("""(?:/mvu_zod\.js|/MagVarUpdate(?:@[^/]+)?/|/(?:zod|lodash|js-yaml|yaml)(?:@|/|\?|$))""", RegexOption.IGNORE_CASE)
    }
}

/** 导入只保存角色卡原文。进入已启用的会话后才按原顺序展开脚本目录。 */
internal class TavernHelper(val scripts: List<TavernScript>, val variables: JsonObject?)

internal fun readTavernHelper(original: String?): TavernHelper {
    if (original == null || ("tavern_helper" !in original && "TavernHelper_" !in original)) {
        return TavernHelper(emptyList(), null)
    }
    val root = Json.parseToJsonElement(original).jsonObject
    val data = root["data"] as? JsonObject ?: root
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
    val scripts = buildList {
        fun collect(items: JsonElement?, parent: Boolean) {
            for (entry in (items as? JsonArray).orEmpty()) {
                val raw = entry as? JsonObject ?: continue
                val type = (raw["type"] as? JsonPrimitive)?.contentOrNull
                val item = if (type == "script" && raw["value"] is JsonObject) raw["value"]!!.jsonObject else raw
                fun value(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
                val enabled = parent && value("enabled") != "false"
                val children = item["scripts"] as? JsonArray
                    ?: if (type == "folder") item["value"] as? JsonArray else null
                if (children != null) {
                    collect(children, enabled)
                    continue
                }
                val code = value("content")?.takeIf { it.isNotBlank() } ?: continue
                val id = value("id")?.takeIf { it.isNotBlank() } ?: "script-$size"
                add(TavernScript(id, value("name").orEmpty().ifBlank { "脚本 ${size + 1}" }, code, enabled, item["data"] as? JsonObject,
                    (item["button"] as? JsonObject)?.takeUnless { it["enabled"] == JsonPrimitive(false) }?.get("buttons") as? JsonArray))
            }
        }
        collect(rawScripts, true)
    }
    return TavernHelper(scripts, rawVariables as? JsonObject)
}
