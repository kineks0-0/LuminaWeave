package io.github.kineks0_0.luminaweave.app.plugins.memory

import io.github.kineks0_0.luminaweave.app.plugins.NativeHost
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.RecallItem
import io.github.kineks0_0.luminaweave.domain.plugin.RecallTrace
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RelatedEvents
import io.github.kineks0_0.luminaweave.domain.summary.checkBudget
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Fact

internal data class RecallPreview(
    val included: List<RecallItem> = emptyList(), val inHistory: List<RecallItem> = emptyList(),
    val omitted: List<RecallItem> = emptyList(), val notice: String? = null, val skipped: List<String> = emptyList()
)

// 相邻的命中在原文中连续出现时，显示完整片段，例如把“东码”和“码头”显示为“东码头”。
private fun Fact.phrase(topic: String, word: String): String {
    val rest = topic.substringAfter(word)
    fun suffix(text: String) = text.substringAfter(word, "").commonPrefixWith(rest).takeWhile(Char::isLetterOrDigit)
    return word + maxOf(suffix(path), suffix(content), compareBy { it.length })
}

internal fun RecallTrace.select(
    entries: List<MemoryEntry>, facts: List<Fact>, topic: String, query: String, location: String?
): List<Fact> {
    val byId = entries.associateBy { it.fact.id }
    return LongTermMemory.select(facts, topic) { fact, words, place, recent ->
        val entry = byId.getValue(fact.id)
        val placeId = fact.fields["place"]
        val name = byId[placeId]?.fact?.fields?.get("name")
        val reasons = buildList {
            words.firstOrNull { it in query }?.let { add("本轮「${fact.phrase(topic, it)}」") }
            words.firstOrNull { it !in query && it in location.orEmpty() }?.let { add("当前地点「$location」") }
            words.firstOrNull { it !in query && it !in location.orEmpty() }?.let { add("上文「${fact.phrase(topic, it)}」") }
            if (place != null && name != null) add("关联场所「$name」")
            if (isEmpty() && recent) add("最近补入")
        }
        val title = listOfNotNull(memorySchemas[fact.table]?.label, entry.directory.ifEmpty { null })
            .joinToString(" · ").ifEmpty { "未分类" }
        val content = if (fact.table == "event" && name != null)
            fact.content.replaceFirst("场所 $placeId", "场所 $name") else fact.content
        candidates[fact.id] = RecallItem(title, content, reasons.joinToString(" · "), entry.origin,
            entry.source?.firstIncluded ?: entry.recordedAt - 1, fact.id)
    }
}

/** 只合成本地提示词，不触发发送、辅助判定或压缩。 */
internal fun NativeHost.previewRecall(chat: Conversation, question: String): RecallPreview {
    if (provider(chat) !== LongTermMemory) return RecallPreview(notice = "试问需要启用内置长期记忆")
    val query = question.trim()
    if (query.isEmpty()) return RecallPreview(notice = "请输入试问内容")
    val trace = RecallTrace()
    val plan = chat.promptPlan(input = query, turnData = chat.active.draftData.takeIf { query == chat.draft.trim() },
        recallTrace = trace)
    if (plan.input.promptTurn.isBlank()) return RecallPreview(notice = "本轮输入经过滤后为空")
    val result = plan.compose(debug = true)
    val output = plan.input.local?.output
    val sources = result.parts.filter { it.purpose == PromptPurpose.Recall }.map { it.source }
    val included = mutableListOf<RecallItem>()
    val omitted = mutableListOf<RecallItem>()
    val previous = mutableListOf<RecallItem>()
    for (fact in output?.recalled.orEmpty()) {
        val item = trace.candidates.remove(fact.id) ?: continue
        if ("长期记忆" in sources) included.add(item) else omitted.add(item.copy(reason = "预设未带入"))
    }
    for (excerpt in output?.excerpts.orEmpty()) {
        val item = trace.excerpts.getValue(excerpt)
        if (RelatedEvents in sources) included.add(item) else {
            val reason = result.traces.firstOrNull { it.source == RelatedEvents && it.position == null }?.reason
            omitted.add(item.copy(reason = reason ?: "预设未带入"))
        }
    }
    for ((id, item) in trace.candidates) {
        val source = trace.inHistory[id]
        when {
            source != null -> previous.add(item.copy(reason = source))
            item.reason.isEmpty() -> omitted.add(item.copy(reason = "未匹配"))
            else -> omitted.add(item.copy(reason = "超出 ${LongTermMemory.recallLimit} 条上限"))
        }
    }
    val budget = plan.input.scan.model?.let {
        plan.input.checkBudget(result.parts, it, chat.memory.model ?: it, trace.uncovered)
    }
    if (budget?.turnTooLarge == true) return RecallPreview(notice = "本轮输入已超出可用预算")
    val notice = when {
        included.isEmpty() && previous.isEmpty() -> "当前没有可用依据"
        budget == null -> "未配置聊天模型，未检查输入预算"
        budget.compress > 0 -> "发送时需要压缩，当前显示压缩前的结果"
        budget.excess > 0 -> "当前提示词超出输入预算，无法直接发送"
        else -> null
    }
    val skipped = buildList {
        if (chat.chatAgent) add("聊天辅助")
        if (plan.input.settings.usesBooks && plan.input.books.any { book ->
                book.entries.any { it.enabled && it.rules.aiCondition != null }
            }) add("世界书 AI 判定")
    }
    return RecallPreview(included, previous, omitted, notice, skipped)
}
