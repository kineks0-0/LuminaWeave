package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryRules
import kotlin.test.*

class WorldBookMatchingTest {
    private val door = WorldEntry("仓库", "东岸", listOf("码头", "栈桥"), secondaryKeys = listOf("船票", "密令"))
    private fun scan(turn: String, entries: List<WorldEntry>, vararg history: String, depth: Int = 5): PromptResult {
        val path = history.mapIndexed { i, text -> ChatMessage(i + 1, i, i % 2 == 0, text) }
        val input = PromptInput(turn, path, books = listOf(WorldBook("port", "港口", entries)), scanDepth = depth)
        return ChatComponents.worldBooks.evaluate(input, debug = true)
    }

    @Test
    fun scanOnlyReadsTheRequiredWindowAndKeepsFilteredAiContext() {
        val visited = mutableSetOf<Int>()
        val history = object : AbstractList<ChatMessage>() {
            override val size = 500
            override fun get(index: Int): ChatMessage {
                visited += index
                return ChatMessage(index + 1, index, false, "码头秘密")
            }
        }
        val entry = WorldEntry("仓库", "东岸", listOf("码头"), scanDepth = 2, rules = EntryRules(aiCondition = "在港口"))
        val book = WorldBook("port", "港口", listOf(entry, entry.copy(constant = true, scanDepth = 500),
            entry.copy(enabled = false, scanDepth = 400)))
        val questions = BookQuestions()
        val input = PromptInput("走吧", history, books = listOf(book), scripts = listOf(
            RegexScript(find = "码头秘密", replace = "港口", promptOnly = true, minDepth = 1, maxDepth = 1)
        ), scan = ScanOptions(questions = questions))
        ChatComponents.worldBooks.evaluate(input)
        assertEquals(setOf(499), visited)
        assertEquals(listOf("本轮输入：走吧", "消息 500：港口"), questions.batches.keys.single())
        val filtered = BookQuestions()
        ChatComponents.worldBooks.evaluate(input.copy(scan = ScanOptions(afterRegex = true, questions = filtered)))
        assertTrue(filtered.batches.isEmpty())
        assertEquals(setOf(499), visited)
        assertEquals("港口", input.promptHistory.last())
    }

    @Test
    fun allConditionsRequireAPrimaryKeyAndIgnoreEmptyFilters() {
        val entries = KeyCondition.entries.map { door.copy(condition = it, text = it.name) }
        fun hits(input: String) = scan(input, entries).parts.map { KeyCondition.valueOf(it.text) }
        assertTrue(hits("船票和密令").isEmpty())
        assertEquals(listOf(KeyCondition.NoneOf, KeyCondition.NotAll), hits("码头"))
        assertEquals(listOf(KeyCondition.AnyOf, KeyCondition.NotAll), hits("码头、码头、船票、船票"))
        assertEquals(listOf(KeyCondition.AnyOf, KeyCondition.AllOf), hits("栈桥、密令和船票"))
        assertEquals(4, scan("码头", entries.map { it.copy(secondaryKeys = emptyList()) }).parts.size)
    }

    @Test
    fun keysCanSpanMessagesButNeverJoinAcrossTheBoundary() {
        val entry = door.copy(condition = KeyCondition.AllOf)
        val result = scan("密令", listOf(entry), "去码头", "带船票", depth = 3)
        assertEquals("东岸", result.parts.single().text)
        assertContains(result.traces.single().input, "消息 2 · 带船票")
        assertTrue(scan("密令", listOf(entry), "去码头", "带船票", depth = 2).parts.isEmpty())
        val split = scan("票和密令", listOf(entry), "码头", "船")
        assertTrue(split.parts.isEmpty())
        assertContains(split.traces.single().reason, "附加条件未满足")
        val negative = door.copy(condition = KeyCondition.NoneOf)
        assertTrue(scan("码头", listOf(negative), "船票", depth = 2).parts.isEmpty())
        assertEquals(1, scan("码头", listOf(negative), "船票", depth = 1).parts.size)
    }

    @Test
    fun entryDepthOverridesGlobalAndZeroSkipsOnlyKeywordMatching() {
        val entry = door.copy(secondaryKeys = emptyList())
        val books = listOf(entry, entry.copy(text = "短", scanDepth = 4), entry.copy(text = "零", scanDepth = 0),
            entry.copy(text = "常驻", constant = true, scanDepth = 0))
        fun hits(depth: Int) = scan("走吧", books, "码头", "一", "二", "三", depth = depth).parts.map { it.text }
        assertEquals(listOf("东岸", "常驻"), hits(5))
        assertEquals(listOf("常驻"), hits(4))
        assertEquals(listOf("短", "常驻"), scan("码头", books, depth = 0).parts.map { it.text })
        assertEquals(listOf("东岸", "短", "常驻"), scan("码头", books).parts.map { it.text })
    }

    @Test
    fun caseSensitivityAppliesToBothKeywordLists() {
        val entry = door.copy(keys = listOf("PORT"), secondaryKeys = listOf("FOG"))
        val sensitive = entry.copy(caseSensitive = true)
        assertEquals(1, scan("port fog", listOf(entry, sensitive)).parts.size)
        assertTrue(scan("PORT fog", listOf(sensitive)).parts.isEmpty())
        assertTrue(scan("port FOG", listOf(sensitive)).parts.isEmpty())
        assertEquals(1, scan("PORT FOG", listOf(sensitive)).parts.size)
    }
}
