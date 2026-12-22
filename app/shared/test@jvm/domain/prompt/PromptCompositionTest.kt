package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*

class PromptCompositionTest {
    private val key = listOf("码头")
    private val port = WorldBook("port", "港城", listOf(WorldEntry("码头", "日落时停航", key)))
    private val atlas = WorldBook("atlas", "港城", listOf(WorldEntry("码头", "坐标（12，8）", key)))
    private val mapBook = worldBookComponent(listOf(atlas), scanDepth = 1, source = "地图")
    private val mapFormat = PromptComponent { add(PromptPart("system", "只返回坐标", "地图格式")) }
    private val chat = PromptInput(
        turn = "出发吧",
        history = listOf(ChatMessage(1, 0, false, "码头见"), ChatMessage(2, 1, true, "好", senderId = "rain")),
        role = Role.Lan, persona = Persona("rain", "小雨"), books = listOf(port),
        profiles = mapOf("rain" to Persona("rain", "小雨"))
    )

    @Test
    fun historyTagsExcludeInjectedContextAndTheCurrentTurn() {
        val parts = PromptPlan(chat, listOf(ChatComponents.history, ChatComponents.turn)).compose().parts
        val book = PromptPart("user", "世界书", purpose = PromptPurpose.WorldBook)
        val split = listOf(parts[0], book, parts[1], parts[2])
        assertEquals(listOf("<对话历史>", "码头见", "</对话历史>", "世界书", "<对话历史>", "好", "</对话历史>", "出发吧"),
            split.modelMessages().map { it.text })
    }

    @Test
    fun independentRequestUsesOnlySelectedComponentsAndSources() {
        assertTrue(PromptPlan().compose().parts.isEmpty())
        val query = PromptInput(turn = "东岸码头")
        val plan = PromptPlan(query, listOf(mapBook, mapFormat, ChatComponents.turn))
        val result = plan.compose(debug = true)
        assertEquals(listOf("坐标（12，8）", "只返回坐标", "东岸码头"), result.parts.map { it.text })
        assertEquals("地图 · 港城 · 码头", result.parts.first().source)
        assertEquals(result.parts, plan.compose().parts)
        assertTrue(mapBook.evaluate(chat).parts.isEmpty())
        assertEquals("日落时停航", ChatComponents.worldBooks.evaluate(chat).parts.single().text)
    }

    @Test
    fun movingHistoryDoesNotChangeMatchingOrTracePositions() {
        val order = with(ChatComponents) { listOf(history, character, identity, worldBooks, turn) }
        val composition = PromptPlan(chat, order).evaluate(debug = true)
        val result = composition.result()
        assertEquals(listOf("消息 1", "消息 2", "角色与身份", "世界书 · 港城 · 码头", "本轮输入"),
            result.parts.map { it.source })
        assertEquals(listOf(0, 1, 2, 2, 3, 4), result.traces.map { it.position })
        assertEquals("小雨", result.parts[1].speaker)
        val reordered = composition.result(with(ChatComponents) { listOf(identity, worldBooks, character, turn) })
        assertEquals(listOf("用户设定", "世界书 · 港城 · 码头", "角色设定", "本轮输入"),
            reordered.parts.map { it.source })
        assertEquals("消息 1 命中「码头」", reordered.traces[1].reason)
        assertEquals(listOf(0, 1, 2, 3), reordered.traces.map { it.position })
        assertEquals(result, composition.result())
    }

    @Test
    fun outputOrderNeverChangesComponentEvaluation() {
        val calls = mutableListOf<String>()
        fun block(name: String) = PromptComponent {
            calls.add(name)
            add(PromptPart("system", name, name))
        }
        val first = block("场景")
        val second = block("摘要")
        val combination = PromptPlan(components = listOf(first, second)).evaluate(debug = true)
        val reversed = combination.result(listOf(second, first))
        assertEquals(listOf("摘要", "场景"), reversed.parts.map { it.text })
        assertEquals(listOf(0, 1), reversed.traces.map { it.position })
        assertEquals("场景", combination.result(listOf(first)).parts.single().text)
        val replaced = combination.result(listOf(mapFormat, first))
        assertEquals(listOf("只返回坐标", "场景"), replaced.parts.map { it.text })
        assertEquals(listOf("场景", "摘要"), calls)
    }

    @Test
    fun derivedRequestCanAddItsOwnBookAndReplaceFormatWithoutChangingSiblings() {
        val input = chat.copy(turn = "去码头", local = LocalPrompt("剧场", format = "用台词回答"))
        val main = PromptPlan(input, PromptPreset.Standard.defaults.components).evaluate()
        val original = main.result()
        val map = main.derive(components = with(ChatComponents) {
            listOf(character, identity, worldBooks, mapBook, mapFormat, turn)
        })
        val sibling = main.derive(components = listOf(ChatComponents.format, ChatComponents.turn))
        assertEquals(listOf("日落时停航", "坐标（12，8）", "只返回坐标", "去码头"),
            map.result().parts.drop(1).map { it.text })
        assertEquals(listOf("用台词回答", "去码头"), sibling.result().parts.map { it.text })
        assertEquals(original, main.result())
        assertTrue(original.parts.none { it.text.contains("坐标") })
    }

    @Test
    fun shortenedInputRecomputesMatchesButReusesTheChosenComponents() {
        var reads = 0
        val memory = PromptComponent(Derivation.Reuse) {
            reads++
            add(PromptPart("system", "上次约在码头", "记忆"))
        }
        val summary = PromptComponent { input ->
            add(PromptPart("system", "历史共 ${input.history.size} 条", "摘要"))
        }
        val main = PromptPlan(chat, listOf(memory, summary, ChatComponents.worldBooks)).evaluate(debug = true)
        assertEquals(listOf("上次约在码头", "历史共 2 条", "日落时停航"), main.result().parts.map { it.text })
        val short = main.derive(chat.copy(history = chat.history.takeLast(1))).result()
        assertEquals(listOf("上次约在码头", "历史共 1 条"), short.parts.map { it.text })
        assertEquals("复用", short.traces.first().reason)
        assertNull(short.traces.last().position)
        assertEquals(1, reads)
    }
}
