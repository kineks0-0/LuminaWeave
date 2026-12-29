package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.renameScripts
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import kotlinx.serialization.json.*

// 各来源的脚本目录包含停用项，运行列表仅包含实际启动的脚本。
internal fun Conversation.tavernProfile(persona: String?, scripts: List<TavernScript>, presetAliases: Map<String, String>) = buildJsonObject {
    put("description", role.bio)
    put("personality", role.personality)
    put("scenario", role.scenario)
    put("mes_example", role.examples)
    put("first_mes", role.opening)
    putJsonArray("alternate_greetings") {
        role.openings.forEachIndexed { index, text -> if (index != role.defaultOpening) add(text) }
    }
    val original = role.originalJson?.let { Json.parseToJsonElement(it.removePrefix("\uFEFF")).jsonObject }
    val fields = original?.get("data") as? JsonObject ?: original
    for (key in listOf("creator", "creator_notes", "character_version", "tags", "system_prompt", "post_history_instructions")) {
        fields?.get(key)?.let { put(key, it) }
    }
    persona?.let { library.profiles[it] }?.let {
        put("personaDescription", it.bio)
        put("defaultPersona", persona == library.defaultPersona)
    }
    putJsonObject("regexes") {
        for (group in scriptGroups) put(group.owner.source.name.lowercase(), group.rules.map {
            it.copy(enabled = (scriptOverrides[group.key(it)] ?: it.enabled) && it.error == null)
        }.scriptsJson())
    }
    if (scripts.any { !it.preset }) put("scriptTrees", role.tavernHelper.trees)
    if (scripts.any { it.preset }) put("presetScriptTrees", presetHelper.trees.renameScripts(presetAliases))
}

internal fun Conversation.tavernPresetData() = buildJsonObject {
    val settings = library.settingsFor(preset)
    putJsonArray("prompts") {
        for (block in settings.blocks) addJsonObject {
            val id = when (block.type) {
                BlockType.Main -> "main"
                BlockType.Character -> "charDescription"
                BlockType.Identity -> "personaDescription"
                BlockType.Examples -> "dialogueExamples"
                BlockType.History -> "chatHistory"
                BlockType.BeforeCharacter -> "worldInfoBefore"
                BlockType.AfterCharacter -> "worldInfoAfter"
                else -> block.entry?.id ?: block.type.name
            }
            put("id", id)
            put("name", block.title)
            put("enabled", block.enabled)
            put("role", block.messageRole(false).wire)
            if (block.editable) put("content", block.text)
            if (block.type != BlockType.Main) putJsonObject("position") {
                put("type", if (block.depth == null) "relative" else "in_chat")
                block.depth?.let { put("depth", it); put("order", 100) }
            }
        }
    }
    putJsonArray("prompts_unused") {
        for (entry in settings.unusedTexts) addJsonObject {
            put("id", entry.id)
            put("name", entry.title)
            put("content", entry.text)
            put("role", "system")
            put("enabled", false)
            putJsonObject("position") { put("type", "relative") }
        }
    }
}
