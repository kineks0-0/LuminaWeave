package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.applyVariable
import kotlin.random.Random

private val macro = Regex("""\{\{(.*?)\}\}""", RegexOption.DOT_MATCHES_ALL)

internal val PromptText.isTavern get() = id.startsWith("v2:") || id.startsWith("st:")

/** 按启用顺序解析酒馆预设的文本变量，作用域只在本次合成内。 */
internal fun PromptInput.renderTavernTexts(): Map<String, String> = buildMap {
    val variables = story?.values.orEmpty().toMutableMap()
    val globals = story?.globals.orEmpty().toMutableMap()
    fun historyText(user: Boolean? = null): String {
        val index = history.indexOfLast { user == null || it.fromUser == user }
        return promptHistory.getOrNull(index).orEmpty()
    }
    // 同一轮的预览、预算复核和发送使用相同的选项。
    val random = Random(history.lastOrNull()?.id ?: 0)
    for (block in settings.blocks) {
        val entry = block.entry ?: continue
        if (!block.enabled || !entry.isTavern) continue
        val body = macro.replace(story?.expandTyped(entry.text) ?: entry.text) { match ->
            val token = match.groupValues[1].trim()
            val args = token.substringAfter("::")
            val op = token.substringBefore("::").lowercase()
            val value = if (op.endsWith("globalvar")) globals.applyVariable(op.replace("global", "") + "::" + args)
                else variables.applyVariable(token)
            value ?: when {
                token == "lastmessage" -> promptTurn.ifBlank { historyText() }
                token == "description" -> expand(role?.bio.orEmpty())
                token == "personality" -> expand(role?.personality.orEmpty())
                token == "scenario" -> expand(role?.scenario.orEmpty())
                token == "persona" -> expand(user?.bio.orEmpty())
                token == "newline" -> "\n"
                token == "space" -> " "
                token == "noop" -> ""
                token.startsWith("//") || token == "trim" -> ""
                token.startsWith("random::") -> args.split(if ("::" in args) "::" else ",").random(random)
                token.startsWith("roll 1d") -> token.substringAfter("1d").toIntOrNull()?.takeIf { it > 0 }
                    ?.let { (random.nextInt(it) + 1).toString() } ?: match.value
                token == "lastusermessage" -> promptTurn.ifBlank { historyText(true) }
                token == "lastcharmessage" -> historyText(false)
                else -> expand(match.value)
            }
        }
        put(entry.id, if ("{{trim}}" in entry.text) body.trim() else body)
    }
}
