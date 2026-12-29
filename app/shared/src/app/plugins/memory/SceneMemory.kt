package io.github.kineks0_0.luminaweave.app.plugins.memory

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.RecallItem
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.sdk.Fact
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val arrival = Regex("(?:来到|回到|抵达|到达|走进|身处|返回)了?\\s*$")
private val future = Regex("明天|打算|约好|准备|想要|如果|计划|将要|等到")

internal fun Collection<Fact>.resolvePlace(value: String?): Fact? = value?.let { name ->
    firstOrNull { it.table == "place" && it.id == name }
        ?: singleOrNull { it.table == "place" && it.fields["name"] == name }
}

/** 场所表是地点目录。当前位置来自角色卡、记忆中的明确定位或近期已经发生的转场。 */
internal fun Conversation.currentPlace(
    branch: Branch, context: MessageContext, facts: List<Fact>, turn: String = ""
): Fact? {
    val places = facts.filter { it.table == "place" }
    if (places.isEmpty()) return null
    if (role.locationPath.isNotEmpty()) {
        val location = branch.variable(context.path.size, role.locationPath)
        return places.resolvePlace((location as? JsonPrimitive)?.contentOrNull)
    }
    val saved = facts.firstOrNull { it.uniquePath == "我/当前位置" }
    val recent = context.visible.takeLast(6).takeLastWhile { context.path[it].id != saved?.message }
    val lines = recent.map(context::compact) + turn
    for (line in lines.asReversed()) {
        for (part in line.split('。', '！', '\n').asReversed()) {
            if (part.isBlank() || '？' in part || future.containsMatchIn(part)) continue
            val matches = places.filter { place ->
                val name = place.fields["name"] ?: return@filter false
                val index = part.lastIndexOf(name)
                index > 0 && arrival.containsMatchIn(part.take(index))
            }
            if (matches.isNotEmpty()) return matches.singleOrNull()
        }
    }
    return places.resolvePlace(saved?.content)
}

/** 物品只能在事件自己的来源范围内帮助识别改写，其他阶段仍可讲述它的来历。 */
internal class SceneEvent(val text: String, private val source: IntRange?, private val item: String?) {
    fun mentionedIn(body: String, range: IntRange) = text in body ||
        source != null && source.first in range && source.last in range && item != null && item in body
}

internal fun List<MemoryEntry>.sceneEvents(facts: List<Fact>): Map<String, SceneEvent> {
    val events = facts.filter { it.table == "event" }
    if (events.isEmpty()) return emptyMap()
    val items = filter { it.fact.table == "item" }.mapNotNull { it.fact.fields["name"] }
        .groupingBy { it }.eachCount().filterValues { it == 1 }.keys
    return buildMap {
        for (fact in events) {
            val text = fact.fields["summary"] ?: continue
            val source = this@sceneEvents.firstOrNull { it.fact.id == fact.id }?.source?.range
            val item = items.singleOrNull { it in text }
            put(fact.id, SceneEvent(text, source, item))
        }
    }
}

private fun SummaryHistory.recentText(): Sequence<String> {
    val last = context.visible.lastOrNull() ?: return emptySequence()
    // 重试时末尾用户消息是本轮输入，不占历史条数。
    val sent = context.input.turn.isEmpty() && context.path[last].fromUser
    val limit = context.input.settings.historyLimit + if (sent) 1 else 0
    return context.visible.asReversed().asSequence().take(limit).takeWhile { it >= covered }.map(context::prompt)
}

internal fun SummaryHistory.includedIn(event: SceneEvent): String? =
    selected.firstOrNull { event.mentionedIn(it.text, it.range) }?.label
        ?: "近期原文".takeIf { recentText().any { event.text in it } }

private val askingForWords = Regex("原话|怎么回答|怎么说的|说过什么|当时说了什么")

/** 只从被合并的旧阶段补充情节。摘录没有可写入的记忆 ID。 */
internal fun SummaryHistory.excerpts(
    query: String, place: Fact?, facts: List<Fact>, events: Collection<SceneEvent>, terms: Set<String>,
    sources: MutableMap<String, RecallItem>? = null
): List<String> {
    if (stages.isEmpty()) return emptyList()
    val names = buildSet {
        addAll(terms)
        place?.fields?.get("name")?.let(::add)
        facts.filter { it.table == "place" || it.table == "item" }.mapNotNull { it.fields["name"] }
            .filterTo(this) { it in query }
        facts.filter { it.table == "event" }.mapNotNull { it.fields["people"] }
            .flatMap { it.split('、', '，', ',', ' ') }.filterTo(this) { it.length > 1 && it in query }
    }
    val keywords = query.windowed(2).filter { it.all(Char::isLetterOrDigit) }.distinct()
    fun nameIn(text: String) = names.firstOrNull { text.contains(it, ignoreCase = true) }
    fun matches(text: String) = nameIn(text) != null ||
        keywords.count { it in text } >= minOf(2, keywords.size.coerceAtLeast(1))
    fun basis(text: String): String {
        val hit = nameIn(text) ?: keywords.first { it in text }
        return if (hit in query) "本轮「$hit」" else "当前地点「$hit」"
    }
    val quote = askingForWords.containsMatchIn(query)
    val candidates = stages.asReversed().filter { stage ->
        (quote || selected.any { it.kind == SummaryKind.Merge && stage.covered <= it.covered }) &&
            matches(stage.text)
    }
    if (candidates.isEmpty()) return emptyList()
    val sent = selected.joinToString("\n") { it.text } + "\n" +
        recentText().joinToString("\n")
    val found = linkedMapOf<String, String>()
    for (stage in candidates) {
        if (quote) {
            val index = stage.range.lastOrNull { matches(context.compact(it)) }
            if (index != null) {
                for (i in index..minOf(index + 1, stage.range.last)) {
                    val text = context.compact(i)
                    if (text.isBlank() || text.length > 480 || text in sent) continue
                    val who = if (context.path[i].fromUser) "用户" else "角色"
                    val excerpt = "第 ${i + 1} 条 · $who\n$text"
                    found[text] = excerpt
                    sources?.put(excerpt, RecallItem("原文摘录 · $who", text,
                        if (i == index) "追问原话 · 只读" else "相邻原文 · 只读", "第 ${i + 1} 条", i))
                }
                if (found.isNotEmpty()) break
            }
            if (stage in selected) continue
        }
        for (line in stage.text.split('。', '！', '？', '!', '?', '\n')) {
            if (line.isBlank() || !matches(line)) continue
            val text = line.split('，', '；').filterNot { clause ->
                clause.isBlank() || clause in sent || events.any { it.mentionedIn(clause, stage.range) || clause in it.text }
            }.joinToString("，").trim()
            if (text.isEmpty() || !matches(text)) continue
            val excerpt = "${stage.label} · $text"
            found[text] = excerpt
            sources?.put(excerpt, RecallItem("摘要摘录", text, "${basis(text)} · 只读", stage.label,
                stage.source?.firstIncluded ?: stage.range.first))
            if (found.size == 2) return found.values.toList()
        }
    }
    return found.values.toList()
}
