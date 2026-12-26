package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*

class WorldBookPlacementTest {
    private val before = BookPosition.BeforeCharacter
    private val after = BookPosition.AfterCharacter
    private val role = Role("guide", "向导", examples = "示例")
    private val persona = Persona(name = "小雨")
    private val entry = WorldEntry("地理", "渡口", listOf("码头"), position = before)
    private val book = WorldBook("port", "港口", listOf(
        entry.copy(text = "默认", position = BookPosition.Default),
        entry.copy(text = "暗号", position = after),
        entry.copy(text = "未指定"),
        entry.copy(text = "乙", insertionOrder = 20.0),
        entry.copy(text = "甲", insertionOrder = 10.0),
        entry.copy(text = "乙", insertionOrder = 20.0),
        entry.copy(text = "未命中", keys = listOf("暗号"))
    ))

    @Test
    fun orderingIsStablePerBookAndTracesLocateEveryOccurrence() {
        val second = WorldBook("east", "东岸", listOf(entry.copy(text = "另一本", insertionOrder = 1.0)))
        val plan = PromptPlan(role, persona, emptyList(), "码头", listOf(book, second),
            local = LocalPrompt("剧场", "清晨", "简短回答"))
        val debug = plan.compose(debug = true)
        val parts = debug.parts
        assertEquals(plan.compose().parts, parts)
        assertEquals(listOf("甲", "乙", "乙", "未指定", "另一本"), parts.take(5).map { it.text })
        assertEquals("角色设定", parts[5].source)
        assertEquals("暗号", parts[6].text)
        assertEquals("用户设定", parts[7].source)
        assertEquals(listOf("示例对话：示例", "清晨", "默认", "码头", "简短回答"), parts.drop(8).map { it.text })
        assertEquals(parts.indices.toList(), debug.traces.mapNotNull { it.position })
        assertEquals(1, debug.traces.count { it.position == null })
        for (trace in debug.traces) trace.position?.let { assertEquals(trace.source, parts[it].source) }
    }

    @Test
    fun emptyGroupKeepsTheMergedRoleAndDisabledCharacterDoesNotDropBooks() {
        val first = book.copy(entries = listOf(entry, entry.copy(position = after, keys = listOf("远山"))))
        val plan = PromptPlan(role, persona, emptyList(), "码头", listOf(first))
        val result = plan.compose(debug = true)
        assertEquals("角色与身份", result.parts[1].source)
        assertEquals(listOf("角色设定", "用户设定"), result.parts.fragments().filter { it.position == 1 }.map { it.source })
        val noRole = PromptPlan(plan.input.copy(settings = PromptSettings(character = false)), plan.components).compose()
        assertEquals("渡口", noRole.parts.first().text)
        assertEquals("用户设定", noRole.parts[1].source)
        val removed = plan.evaluate().result(plan.components.filterNot { it === ChatComponents.character })
        assertEquals(noRole.parts, removed.parts)
        val off = plan.evaluate().derive(plan.input.copy(settings = PromptSettings(worldBooks = false))).result()
        assertTrue(off.parts.none { it.source.startsWith("世界书") })
    }

    @Test
    fun changingTheOutputOrderUsesOneEvaluationAndShorterHistoryRecomputesAllGroups() {
        var calls = 0
        val blocks = PromptComponent {
            calls++
            add(PromptPart("system", "前"), position = before)
            add(PromptPart("system", "后"), position = after)
        }
        val order = listOf(BookGroup(blocks, before), BookGroup(blocks, after))
        val computed = PromptPlan(components = order).evaluate()
        assertEquals(listOf("前", "后"), computed.result().parts.map { it.text })
        assertEquals(listOf("后", "前"), computed.result(order.reversed()).parts.map { it.text })
        assertEquals(1, calls)
        val history = listOf(ChatMessage(1, 0, true, "码头"), ChatMessage(2, 1, false, "好"))
        val plan = PromptPlan(role, persona, history, "走吧", listOf(book))
        assertEquals(6, plan.compose(omitHistory = true).parts.count { it.source.startsWith("世界书") })
        assertTrue(plan.compose(recent = 1).parts.none { it.source.startsWith("世界书") })
    }
}
