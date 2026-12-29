package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.BookSource
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.domain.llm.MvuFormat
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.sdk.PluginStorage
import kotlinx.serialization.json.JsonObject

private fun WorldBook.tagged() = entries.any {
    it.title.contains("[mvu_update]", true) || it.title.contains("[mvu_plot]", true)
}

internal fun Conversation.supportsMvuAnalysis(): Boolean {
    val primary = library.bookUses(this).firstOrNull { BookSource.Character in it.sources && !it.disabled }
    val book = library.worldBooks[primary?.id] ?: return false
    return book.withTavernEntries(storyReplay?.books?.get(book.id)).tagged()
}

internal data class MvuPreview(
    val target: ChatMessage, val preset: String, val blocks: List<String>,
    val before: JsonObject?, val after: JsonObject?
)

internal fun Branch.matchesMvuTarget(target: ChatMessage): Boolean {
    val last = messages.lastOrNull() ?: return false
    val owner = tavernPageOwner(id)
    return last.variableKey == target.variableKey && last.extension(owner) == target.extension(owner)
}

internal enum class RequestStrategy(val label: String) {
    Serial("依次请求"), Parallel("同时请求"), Fallback("首次失败后并发")
}

internal data class MvuOptions(
    val model: String = "",
    val auto: Boolean = false,
    val format: MvuFormat = MvuFormat.Text,
    val strategy: RequestStrategy = RequestStrategy.Serial,
    val attempts: Int = 1,
    val history: Int = 2,
    val minimum: Int = 0,
    val trigger: String = "",
    val include: String = "",
    val exclude: String = "",
    val instructions: String = ""
) {
    fun automatic(text: String): Boolean {
        val body = text.trim()
        return auto && body.codePointCount(0, body.length) >= minimum &&
            (trigger.isBlank() || pattern(trigger).containsMatchIn(body))
    }

    fun books(all: List<WorldBook>): List<WorldBook> {
        val allow = include.takeIf { it.isNotBlank() }?.let(::pattern)
        val deny = exclude.takeIf { it.isNotBlank() }?.let(::pattern)
        return all.filter { it.tagged() }.map { book ->
            book.copy(entries = book.entries.filter { entry ->
                val title = entry.title
                (!title.contains("[mvu_plot]", true) || title.contains("[mvu_update]", true)) &&
                    allow?.containsMatchIn(title) != false && deny?.containsMatchIn(title) != true
            })
        }
    }
}

private fun pattern(value: String): Regex {
    val end = value.lastIndexOf('/')
    if (!value.startsWith('/') || end < 1) return Regex(value)
    val flags = value.substring(end + 1)
    require(flags.all { it in "gimsu" })
    val options = buildSet {
        if ('i' in flags) add(RegexOption.IGNORE_CASE)
        if ('m' in flags) add(RegexOption.MULTILINE)
        if ('s' in flags) add(RegexOption.DOT_MATCHES_ALL)
    }
    return Regex(value.substring(1, end), options)
}

internal fun PluginStorage.mvuOptions(preset: String): MvuOptions {
    fun value(key: String) = get("$key:$preset").orEmpty()
    return MvuOptions(value("model"), value("auto") == "true",
        MvuFormat.entries.firstOrNull { it.name == value("format") } ?: MvuFormat.Text,
        RequestStrategy.entries.firstOrNull { it.name == value("strategy") } ?: RequestStrategy.Serial,
        value("attempts").toIntOrNull() ?: 1, value("history").toIntOrNull() ?: 2,
        value("minimum").toIntOrNull() ?: 0, value("trigger"), value("include"), value("exclude"), value("instructions"))
}
