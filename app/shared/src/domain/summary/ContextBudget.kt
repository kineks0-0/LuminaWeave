package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.TokenCount
import io.github.kineks0_0.luminaweave.domain.llm.budgetPart
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.prompt.PromptInput
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose

internal data class ContextBudget(
    val tokens: TokenCount, val limit: Int, val turnTooLarge: Boolean, val compress: Int
) {
    val excess get() = tokens.total - limit
}

/** 未覆盖条数在预设截取前统计。只有确实需要压缩时才计算能保留的连续原文。 */
internal fun PromptInput.checkBudget(
    parts: List<PromptPart>, model: ChatModel, summaryModel: ChatModel, uncovered: Int, manualKeep: Int? = null
): ContextBudget {
    val limit = model.inputLimit
    val tokens = countInput(model, parts)
    val current = parts.filter { it.purpose == PromptPurpose.Turn }
    val oversized = tokens.total > limit && current.isNotEmpty() && countInput(model, current).total > limit
    val available = uncovered - if (sent == null) 0 else 1
    val auto = available >= settings.historyLimit || tokens.total >= limit
    if (!settings.history || oversized || available <= 0 || (manualKeep == null && !auto)) {
        return ContextBudget(tokens, limit, oversized, 0)
    }

    val fixed = parts.filterNot { it.dialogue || it.purpose == PromptPurpose.Summary } + current
    val overhead = countInput(model, emptyList()).total
    var space = limit - countInput(model, fixed).total - summaryModel.maxOutput
    val target = settings.retentionTarget(manualKeep ?: settings.keepRecent)
    var kept = 0
    val positions = parts.indices.filter { parts[it].purpose == PromptPurpose.History }.associateBy { parts[it].source }
    for (message in history.asReversed()) {
        if (kept >= target) break
        val index = positions["消息 ${message.id}"]
        val part = when {
            index != null -> parts.budgetPart(index)
            scripts.isEmpty() && story == null -> PromptPart(if (message.fromUser) "user" else "assistant",
                message.text, purpose = if (kept == 0) PromptPurpose.History else PromptPurpose.Fixed)
            else -> null
        }
        if (part != null) space -= countInput(model, listOf(part)).total - overhead
        if (space < 0) break
        kept++
    }
    return ContextBudget(tokens, limit, oversized, available - kept)
}
