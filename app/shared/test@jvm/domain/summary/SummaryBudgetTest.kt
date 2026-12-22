package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.budgetPart
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlin.test.*

class SummaryBudgetTest {
    private val model = ChatModel("m", "s", "local", 8512, 512)

    @Test
    fun eitherLimitTriggersOneCompressionBeforeHistoryIsTruncated() {
        fun check(count: Int, total: Int): Int {
            val history = List(minOf(count, 100)) { ChatMessage(it + 1, it, false, "文") }
            val messages = history.map { PromptPart("assistant", it.text, "消息 ${it.id}", purpose = PromptPurpose.History) }
            val overhead = countInput(model, listOf(PromptPart("system", "")) + messages).total
            val parts = listOf(PromptPart("system", "设".repeat(total - overhead))) + messages
            val budget = PromptInput(history = history).checkBudget(parts, model, model, count)
            assertEquals(total, budget.tokens.total)
            val base = countInput(model, emptyList()).total
            assertEquals(total, base + parts.indices.sumOf { countInput(model, listOf(parts.budgetPart(it))).total - base })
            return budget.compress
        }
        assertEquals(0, check(99, 7999))
        assertEquals(80, check(100, 4000))
        assertEquals(40, check(40, 8000))
        assertEquals(100, check(100, 8000))
        assertEquals(101, check(101, 8100))
    }

    @Test
    fun userAndAssistantInstructionsReserveTheSameSpaceAsSystemText() {
        val input = PromptInput(history = listOf(ChatMessage(1, 0, false, "文".repeat(500))))
        for (role in PromptRole.entries) {
            val parts = listOf(PromptPart(role.wire, "设".repeat(7200)))
            assertEquals(1, input.checkBudget(parts, model, model, 1, manualKeep = 1).compress)
        }
    }

    @Test
    fun keepsOnlyContinuousTailAndExcludesCurrentRetry() {
        val history = listOf("早", "文".repeat(400), "近").mapIndexed { i, text -> ChatMessage(i + 1, i, false, text) }
        val sent = ChatMessage(4, 3, true, "重试")
        val input = PromptInput(turn = sent.text, history = history, sent = sent)
        val parts = listOf(PromptPart("system", "设".repeat(7300)), PromptPart("user", sent.text, purpose = PromptPurpose.Turn))
        assertEquals(2, input.checkBudget(parts, model, model, 4, manualKeep = 3).compress)
        val disabled = input.copy(settings = PromptSettings(emptyList()))
        assertEquals(0, disabled.checkBudget(parts, model, model, 100).compress)
    }
}
