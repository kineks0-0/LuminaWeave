package io.github.kineks0_0.luminaweave.domain.character

import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.readTavernHelper
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withTavernTrees
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import kotlinx.serialization.json.*
import kotlinx.coroutines.delay

private val nameToken = Regex("""\{\{(char|user)\}\}""", RegexOption.IGNORE_CASE)

/** 一次展开两个名称。姓名里若也含有占位符，仍保留姓名原文。 */
internal fun expandNames(text: String, character: String, user: String?): String =
    nameToken.replace(text) { token ->
        if (token.groupValues[1].equals("char", ignoreCase = true)) character else user ?: "用户"
    }

internal data class RoleText(
    val bio: String, val personality: String, val scenario: String, val examples: String, val originalJson: String?
)

/** id 是会话和资料库共用的稳定引用，改名与修改开场白不会改写已有消息。 */
internal class Role(
    val id: String,
    val title: String,
    bio: String = "",
    val openings: List<String> = listOf(""),
    val defaultOpening: Int = 0,
    personality: String = "",
    scenario: String = "",
    examples: String = "",
    val avatar: LibraryImage? = null,
    originalJson: String? = null,
    val openingIds: List<Int> = openings.indices.toList(),
    val scripts: List<RegexScript> = emptyList(),
    detail: Lazy<RoleText>? = null
) {
    val bioPreview = bio.take(120)
    private val text = detail ?: lazyOf(RoleText(bio, personality, scenario, examples, originalJson))
    val bio get() = text.value.bio
    val personality get() = text.value.personality
    val scenario get() = text.value.scenario
    val examples get() = text.value.examples
    val originalJson get() = text.value.originalJson

    override fun equals(other: Any?) = this === other || other is Role && id == other.id &&
        title == other.title && avatar == other.avatar && defaultOpening == other.defaultOpening &&
        openingIds == other.openingIds && text.value == other.text.value &&
        openings == other.openings && scripts == other.scripts

    override fun hashCode() = id.hashCode()

    fun copy(
        id: String = this.id, title: String = this.title, bio: String = this.bio,
        openings: List<String> = this.openings, defaultOpening: Int = this.defaultOpening,
        personality: String = this.personality, scenario: String = this.scenario, examples: String = this.examples,
        avatar: LibraryImage? = this.avatar, originalJson: String? = this.originalJson,
        openingIds: List<Int> = this.openingIds, scripts: List<RegexScript> = this.scripts
    ) = Role(id, title, bio, openings, defaultOpening, personality, scenario, examples, avatar, originalJson, openingIds, scripts)

    val opening get() = openings[defaultOpening]
    val inventoryPath by lazy { inventoryPath(this.originalJson) }
    val locationPath by lazy { locationPath(this.originalJson) }
    val tavernHelper by lazy { readTavernHelper(this.originalJson) }
    val tavernScripts get() = tavernHelper.scripts

    fun withScriptTrees(trees: JsonArray): Role {
        val root = Json.parseToJsonElement(requireNotNull(originalJson).removePrefix("\uFEFF")).jsonObject
        val data = root["data"] as? JsonObject
        val next = if (data == null) root.withTavernTrees(trees)
            else JsonObject(root + ("data" to data.withTavernTrees(trees)))
        return copy(originalJson = next.toString())
    }

    fun greeting(index: Int, persona: String?): String =
        expandNames(openings[index], title, persona)

    /** 旧消息只保留了展开后的文本。改名不应将同一开场误判为两个版本。 */
    fun matchesLegacyGreeting(index: Int, text: String): Boolean {
        val template = openings.getOrNull(index) ?: return false
        val literals = nameToken.split(template)
        if (literals.size == 1) return template == text
        if (!text.startsWith(literals.first()) || !text.endsWith(literals.last())) return false
        var offset = literals.first().length
        for (i in 1 until literals.lastIndex) {
            val position = text.indexOf(literals[i], offset)
            if (position < 0) return false
            offset = position + literals[i].length
        }
        return offset <= text.length - literals.last().length
    }

    companion object {
        val Assistant = Role("Assistant", "AI 助手", "写作、整理思路，或一起聊聊新想法。")
    }
}

internal suspend fun Role.streamSimulatedReply(prompt: String, onText: (String) -> Unit) {
    val text = "$title · 本地模拟回复\n\n${prompt.take(80)}"
    delay(500)
    for (char in text) {
        onText(char.toString())
        delay(76)
    }
}
