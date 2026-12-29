package io.github.kineks0_0.luminaweave.ui.chat.panels.prompt

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*

internal val PromptPart.category get() = when {
    purpose == PromptPurpose.History -> "聊天历史"
    purpose == PromptPurpose.Turn -> "本轮输入"
    purpose == PromptPurpose.WorldBook || source.startsWith("世界书") -> "世界书"
    source.startsWith("文本片段") -> "文本片段"
    else -> source.ifBlank { roleLabel }
}

internal class PreviewBody(
    val label: String, val runs: List<TextRun>, val fragment: PromptFragment? = null
) {
    val text = runs.joinToString("") { it.text }
}

internal class PreviewGroup(
    val title: String, val source: String, val tokens: Int, val bodies: List<PreviewBody>,
    val change: String? = null, val conversation: Boolean = false
)

internal class PromptReview(
    val budget: InputBudget, val order: List<PreviewGroup>, val sources: List<PreviewGroup>,
    val changes: List<PreviewGroup>?, val delta: Int?, val prefix: PromptPrefix?, val reusable: Int
)

internal fun reviewPrompt(
    parts: List<PromptPart>, model: ChatModel?, unit: TokenUnit,
    previous: RequestSnapshot?, branch: Int, scope: RequestScope?
): PromptReview {
    val budget = parts.inputBudget(model)
    val last = previous?.takeIf { it.scope?.branch == branch }
    val old = last?.parts?.inputBudget(model)
    val prefix = if (scope != null && scope == last?.scope) parts.commonPrefix(last.parts) else null
    val changes = last?.changesTo(parts)
    val marks = changes.orEmpty().associateBy { it.after }
    val fragments = parts.fragments().groupBy { it.position }
    fun body(i: Int, tokens: Int? = null): List<PreviewBody> {
        val part = parts[i]
        return fragments.getValue(i).map { fragment ->
            val label = buildList {
                if (tokens != null || part.origins.isNotEmpty() || part.purpose == PromptPurpose.History) add(fragment.source)
                add(part.label)
                if (tokens != null && part.origins.isEmpty()) add(unit.format(tokens))
            }.filter(String::isNotBlank).joinToString(" · ")
            val text = if (part.origins.isEmpty()) fragment.text else fragment.text.removeSuffix("\n")
            PreviewBody(label, listOf(TextRun(text, TextChange.Same)), fragment)
        }
    }
    val order = buildList {
        var i = 0
        var number = 1
        while (i < parts.size) {
            val part = parts[i]
            var end = i + 1
            val title = if (part.purpose == PromptPurpose.History) {
                while (parts.getOrNull(end)?.purpose == PromptPurpose.History) end++
                val first = number
                number += end - i
                "聊天历史 · " + if (first == number - 1) "$first" else "$first–${number - 1}"
            } else part.source.ifBlank { part.roleLabel }
            val indices = i until end
            val labels = indices.mapNotNull { marks[it]?.label }.distinct()
            add(PreviewGroup(title, part.category, indices.sumOf { budget.counts[it] },
                indices.flatMap { body(it) }, if (labels.size > 1) "变化" else labels.singleOrNull()))
            i = end
        }
    }
    val groups = parts.indices.groupBy { parts[it].category }.map { (name, indices) ->
        PreviewGroup(name, name, indices.sumOf { budget.counts[it] }, indices.flatMap { body(it, budget.counts[it]) })
    }
    val sources = (groups + PreviewGroup("请求格式", "请求格式", budget.fixed, emptyList())).sortedByDescending { it.tokens }
    val changed = if (changes == null || old == null) null else buildList<PreviewGroup> {
        val lastKept = parts.indices.lastOrNull { parts[it].dialogue && (it !in marks || marks[it]?.before != null) } ?: -1
        val appended = mutableListOf<Int>()
        for (change in changes) {
            val i = change.before
            val j = change.after
            val before = i?.let { last.parts[it] }
            val after = j?.let { parts[it] }
            if (i == null && j != null && j > lastKept && parts[j].dialogue &&
                (parts[j].purpose == PromptPurpose.Turn || (parts[j].source.substringAfter("消息 ").toIntOrNull() ?: 0) > last.node)) {
                appended.add(j)
                continue
            }
            val part = after ?: requireNotNull(before)
            val runs = when {
                before == null -> listOf(TextRun(part.text, TextChange.Inserted))
                after == null -> listOf(TextRun(part.text, TextChange.Deleted))
                else -> changedText(before.text, after.text)
            }
            val delta = (j?.let { budget.messages[it] } ?: 0) - (i?.let { old.messages[it] } ?: 0)
            add(PreviewGroup(part.source.ifBlank { part.roleLabel }, part.category, delta,
                listOf(PreviewBody(part.label, runs)), change.label))
        }
        val costs = if (old.historyTags == 0) budget.counts else budget.messages
        val tags = budget.historyTags - old.historyTags - appended.sumOf { costs[it] - budget.messages[it] }
        if (tags != 0) {
            add(PreviewGroup("对话历史标签", "聊天历史", tags, emptyList(), if (tags > 0) "新增" else "移除"))
        }
        if (appended.isNotEmpty()) add(PreviewGroup("本轮新增对话 · ${appended.size} 条", "聊天历史",
            appended.sumOf { costs[it] }, appended.flatMap { body(it, costs[it]) }, conversation = true))
    }
    return PromptReview(budget, order, sources, changed, old?.let { budget.total - it.total }, prefix,
        if (model != null) prefix?.estimateTokens(model) ?: 0 else 0)
}
