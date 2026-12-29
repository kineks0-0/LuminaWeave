package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.data.local.preset.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.forScriptExport
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withTavernTrees
import io.github.kineks0_0.luminaweave.domain.regex.presetScripts
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

private val markers = mapOf(
    "worldInfoBefore" to BlockType.BeforeCharacter, "worldInfoAfter" to BlockType.AfterCharacter,
    "charDescription" to BlockType.Character, "charPersonality" to BlockType.Character, "scenario" to BlockType.Character,
    "personaDescription" to BlockType.Identity, "dialogueExamples" to BlockType.Examples, "chatHistory" to BlockType.History
)

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().map { it.jsonObject }
private fun List<JsonObject>.activeOrder() = firstOrNull { it.string("character_id") == "100001" }
    ?: maxByOrNull { it.rows("order").size }

internal data class UnsupportedMarker(val id: String, val title: String, val enabled: Boolean)

private fun JsonObject.unknownMarker(key: String) =
    key !in markers && key != "SPresetSettings" && string("marker") == "true"

internal fun unsupportedMarkers(source: String): List<UnsupportedMarker> {
    val root = Json.parseToJsonElement(source).jsonObject
    val prompts = root.rows("prompts").associateBy { it.string("identifier") }
    val slots = root.rows("prompt_order").activeOrder()?.rows("order") ?: prompts.values
    return slots.mapNotNull { slot ->
        val key = slot.string("identifier")
        val row = prompts[key] ?: slot
        if (key.isBlank() || !row.unknownMarker(key)) return@mapNotNull null
        UnsupportedMarker(key, row.string("name").ifBlank { key },
            slot.string("enabled") != "false" && row.string("enabled") != "false")
    }
}

internal fun importPreset(raw: String, fileName: String? = null): PromptPreset {
    val source = raw.removePrefix("\uFEFF")
    val root = Json.parseToJsonElement(source).jsonObject
    val title = root.string("name").trim().ifBlank {
        fileName.orEmpty().substringBeforeLast('.').trim().ifBlank { "酒馆预设" }
    }
    val id = Uuid.random().toString()
    val prompts = root.rows("prompts").associateBy { it.string("identifier") }
    val local = (root["extensions"] as? JsonObject)?.get("luminaweave") as? JsonObject
    val blocks = mutableListOf<PromptBlock>()
    val unused = mutableListOf<PromptText>()
    if (prompts.isEmpty()) {
        val flat = mapOf("main_prompt" to "主提示词", "nsfw_prompt" to "补充提示词", "jailbreak_prompt" to "后置提示词")
        require(flat.keys.any { root.string(it).isNotBlank() })
        blocks.addAll(PromptSettings().blocks.filterNot { it.type == BlockType.Main })
        for ((key, name) in flat) {
            val body = root.string(key)
            if (body.isBlank()) continue
            val index = when (key) {
                "main_prompt" -> 0
                "nsfw_prompt" -> blocks.indexOfFirst { it.type == BlockType.History }
                else -> blocks.size
            }
            blocks.add(index, PromptBlock(BlockType.Text, entry = PromptText(name, body, "st:$key")))
        }
    } else {
        val selected = root.rows("prompt_order").activeOrder()
        val order = selected?.rows("order") ?: prompts.values.toList()
        val used = mutableSetOf<String>()
        val textIds = local?.get("textIds") as? JsonObject
        fun JsonObject.entry(key: String) = PromptText(string("name").ifBlank { key }, string("content"),
            textIds?.string(key).orEmpty().ifBlank { "st:$key" })
        for (slot in order) {
            val key = slot.string("identifier")
            if (key.isBlank() || !used.add(key)) continue
            val row = prompts[key] ?: slot
            val enabled = slot.string("enabled") != "false" && row.string("enabled") != "false"
            val marker = markers[key]
            if (key == local?.string("main")) {
                blocks.add(PromptBlock(BlockType.Main, enabled, mainText = row.string("content")))
            } else if (marker != null) {
                if (blocks.none { it.type == marker }) blocks.add(PromptBlock(marker, enabled))
                if (marker == BlockType.History && local?.get("positions") == null) blocks.add(PromptBlock(BlockType.Turn))
            } else if (row.string("marker") != "true" && key != "SPresetSettings") {
                val role = when (row.string("role")) {
                    "user", "1" -> PromptRole.User
                    "assistant", "2" -> PromptRole.Assistant
                    else -> PromptRole.System
                }
                val depth = row.string("injection_depth").toIntOrNull()?.takeIf { it >= 0 && row.string("injection_position") == "1" }
                blocks.add(PromptBlock(BlockType.Text, enabled, entry = row.entry(key), role = role, depth = depth))
            }
        }
        for ((key, row) in prompts) {
            if (key != "SPresetSettings" && (key in used || key in markers || row.string("marker") == "true")) continue
            unused.add(row.entry(key))
        }
        for (item in local?.rows("positions").orEmpty()) {
            val type = BlockType.entries.find { it.name == item.string("type") } ?: continue
            if (type == BlockType.Text || blocks.any { it.type == type }) continue
            val at = item.string("index").toIntOrNull() ?: continue
            blocks.add(at.coerceIn(0, blocks.size), PromptBlock(type, item.string("enabled") != "false"))
        }
        // 未提供锚点的预设仍可编排本地角色、世界书和历史。
        for (type in BlockType.entries) {
            if (type == BlockType.Text || blocks.any { it.type == type }) continue
            val index = when (type) {
                BlockType.Main -> 0
                BlockType.Turn -> blocks.size
                else -> blocks.indexOfFirst { it.type == BlockType.History }.takeIf { it >= 0 } ?: blocks.size
            }
            blocks.add(index, PromptBlock(type))
        }
    }
    val texts = (blocks.mapNotNull { it.entry } + unused).associateBy { it.id }
    val memory = (local?.get("compression") as? JsonObject)?.let { data ->
        runCatching { readCompression(data, texts) }.getOrNull()
    } ?: CompressionPreset()
    return PromptPreset(id, title, PromptSettings(
        blocks, historyLimit = local?.string("historyLimit")?.toIntOrNull()?.takeIf { it > 0 } ?: 100,
        worldBooks = local?.string("worldBooks") != "false",
        keepRecent = local?.string("keepRecent")?.toIntOrNull()?.takeIf { it >= 0 } ?: 20,
        compression = memory,
        scriptOverrides = root.presetScripts(), tavernSource = source
    ).readPredictions(local, texts))
}

private fun JsonObject?.updated(edit: JsonObjectBuilder.() -> Unit) = buildJsonObject {
    this@updated?.forEach { (key, value) -> put(key, value) }
    edit()
}

private fun JsonObject.withBinding(scripts: JsonArray): JsonObject {
    val binding = this["RegexBinding"] as? JsonObject ?: return this
    return updated {
        put("RegexBinding", binding.updated {
            if ("regexes" in binding || "scripts" !in binding) put("regexes", scripts)
            if ("scripts" in binding) put("scripts", scripts)
        })
    }
}

private val PromptText.identifier get() = id.substringAfter(':')

/** 酒馆字段保存可互换的内容，应用独有的组件位置和压缩编排放在扩展中。 */
internal fun PromptSettings.exportPreset(
    title: String, presetId: String? = null, scopes: Map<String, JsonObject> = emptyMap()
): String {
    val source = tavernSource?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    val original = source.rows("prompts").associateBy { it.string("identifier") }
    val orders = source.rows("prompt_order")
    val active = orders.activeOrder()
    val slots = active?.rows("order")?.associateBy { it.string("identifier") } ?: original.mapValues { (key, row) ->
        buildJsonObject {
            put("identifier", key)
            put("enabled", row.string("enabled") != "false")
        }
    }
    val rules = scripts.scriptsJson()
    val rows = original.filter { (key, row) -> key in markers || row.string("marker") == "true" }.toMutableMap()
    for ((key, slot) in slots) if (slot.unknownMarker(key) && key !in original) rows[key] = slot
    val ordered = linkedMapOf<String, JsonObject>()
    val positions = mutableListOf<JsonObject>()
    val attached = blocks.mapNotNull { block -> block.entry?.let { it.id to block } }.toMap()
    for (entry in texts) {
        val key = entry.identifier
        val block = attached[entry.id]
        val content = if (key == "SPresetSettings") {
            runCatching { Json.parseToJsonElement(entry.text).jsonObject.withBinding(rules).toString() }.getOrDefault(entry.text)
        } else entry.text
        rows[key] = original[key].updated {
            put("identifier", key)
            put("name", entry.title)
            put("content", content)
            if (block != null) {
                put("role", block.messageRole(false).wire)
                put("enabled", block.enabled)
                put("injection_position", if (block.depth == null) 0 else 1)
                block.depth?.let { put("injection_depth", it) }
            }
        }
    }
    // 导入的 main 是可编辑片段，本地的主提示词可以与它共存。
    val main = if ("main" !in rows) "main" else "luminaweave-main"
    val markerKeys = (if (active == null) markers.keys else slots.keys).groupBy { markers[it] }
    for ((index, block) in order(PresetModule.Chat).withIndex()) {
        val keys = when (block.type) {
            BlockType.Text -> listOf(requireNotNull(block.entry).identifier)
            BlockType.Main -> if (block.text.isEmpty() && main !in slots) emptyList() else listOf(main)
            else -> markerKeys[block.type].orEmpty()
        }
        if (keys.isEmpty()) {
            positions.add(buildJsonObject {
                put("type", block.type.name)
                put("index", index)
                put("enabled", block.enabled)
            })
            continue
        }
        val first = keys.first()
        val keepMarker = first in slots && first in markers && block.enabled ==
            (slots.getValue(first).string("enabled") != "false" && original[first]?.string("enabled") != "false")
        for (key in keys) {
            if (keepMarker && key in rows) {
                ordered[key] = slots.getValue(key)
                continue
            }
            if (block.entry == null) rows[key] = original[key].updated {
                put("identifier", key)
                if (key !in original) put("name", block.title)
                put("system_prompt", true)
                put("marker", block.type != BlockType.Main)
                if (block.type == BlockType.Main) put("content", block.text)
                put("enabled", block.enabled)
            }
            ordered[key] = slots[key].updated {
                put("identifier", key)
                put("enabled", block.enabled)
            }
        }
    }
    // 性格和场景在本地合并到角色设定。用户没有移动组件时，保留酒馆里穿插的文本和扩展锚点。
    val merged = markerKeys[BlockType.Character].orEmpty().drop(1).toSet()
    val visible = slots.keys.filter { it != "SPresetSettings" && rows[it]?.unknownMarker(it) != true }
    val order = if (visible - merged == ordered.keys.toList() - merged) {
        slots.mapNotNull { (key, slot) -> if (key in rows) ordered[key] ?: slot else null }
    } else ordered.values.toMutableList().apply {
        slots.entries.forEachIndexed { index, (key, slot) ->
            if (rows[key]?.unknownMarker(key) == true) add(index.coerceAtMost(size), slot)
        }
    }
    val group = active.updated {
        put("character_id", 100001)
        put("order", JsonArray(order))
    }
    val extensions = source["extensions"] as? JsonObject
    val root = source.withBinding(rules).toMutableMap()
    for (key in listOf("main_prompt", "nsfw_prompt", "jailbreak_prompt")) {
        if (key in root) root[key] = JsonPrimitive(rows[key]?.string("content").orEmpty())
    }
    root.remove("regex_scripts")
    root.remove("regexScripts")
    root["name"] = JsonPrimitive(title)
    root["prompts"] = JsonArray(rows.values.toList())
    root["prompt_order"] = JsonArray(if (active?.string("character_id") == "100001") {
        orders.map { if (it === active) group else it }
    } else orders + group)
    root["extensions"] = extensions.updated {
        put("regex_scripts", rules)
        if (extensions?.containsKey("regexScripts") == true) put("regexScripts", rules)
        (extensions?.get("SPreset") as? JsonObject)?.let { put("SPreset", it.withBinding(rules)) }
        putJsonObject("luminaweave") {
            if (main in rows) put("main", main)
            put("positions", JsonArray(positions))
            put("historyLimit", historyLimit)
            put("worldBooks", worldBooks)
            put("keepRecent", keepRecent)
            put("compression", compression.toJsonObject())
            writePredictions(this@exportPreset)
            putJsonObject("textIds") {
                for (entry in texts) if (!entry.id.startsWith("st:")) put(entry.identifier, entry.id)
            }
        }
    }
    val owner = "preset:$presetId"
    val trees = tavernHelper.trees
    val exported = trees.forScriptExport(owner, scopes)
    val variables = scopes[owner]
    val result = JsonObject(root)
    return if (trees == exported && variables == null) result.toString()
        else result.withTavernTrees(exported, variables).toString()
}
