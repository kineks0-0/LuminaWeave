package io.github.kineks0_0.luminaweave.domain.character

import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.plugin.readTavernHelper
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import kotlinx.coroutines.delay

private val nameToken = Regex("""\{\{(char|user)\}\}""", RegexOption.IGNORE_CASE)

/** 一次展开两个名称。姓名里若也含有占位符，仍保留姓名原文。 */
internal fun expandNames(text: String, character: String, user: String?): String =
    nameToken.replace(text) { token ->
        if (token.groupValues[1].equals("char", ignoreCase = true)) character else user ?: "用户"
    }

/** id 是会话和资料库共用的稳定引用，改名与修改开场白不会改写已有消息。 */
internal data class Role(
    val id: String,
    val title: String,
    val bio: String = "",
    val openings: List<String> = listOf(""),
    val defaultOpening: Int = 0,
    val personality: String = "",
    val scenario: String = "",
    val examples: String = "",
    val avatar: LibraryImage? = null,
    val originalJson: String? = null,
    val openingIds: List<Int> = openings.indices.toList(),
    val scripts: List<RegexScript> = emptyList()
) {
    val opening get() = openings[defaultOpening]
    val tavernHelper by lazy { readTavernHelper(originalJson) }
    val tavernScripts get() = tavernHelper.scripts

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
