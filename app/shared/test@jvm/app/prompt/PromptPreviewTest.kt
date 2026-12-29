package io.github.kineks0_0.luminaweave.app.prompt

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.llm.estimateTokens
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*

class PromptPreviewTest {
    private val east = WorldEntry("渡口地理", "渡口在东岸", listOf("码头"))
    private val book = WorldBook("port", "港城设定", listOf(east,
        WorldEntry("港口", "属于港城", constant = true),
        WorldEntry("暗门", "暗号", listOf("码头"), enabled = false)))
    private val path = listOf(ChatMessage(1, 0, false, "码头见"), ChatMessage(2, 1, true, "等我"),
        ChatMessage(3, 2, false, "好"))

    @Test
    fun prefixComparesOnlyWireContentAndLocatesMergedSources() {
        val first = PromptPart("system", "同一规则", "主提示词")
        val role = PromptPart("system", "角色\n身份甲", "角色与身份", origins = mapOf(0 to "角色设定", 3 to "用户设定"))
        val current = listOf(first, role)
        val previous = listOf(first.copy(source = "旧标题"), role.copy(text = "角色\n身份乙"))
        val prefix = current.commonPrefix(previous)
        assertEquals(listOf("同一规则", "角色\n身份"), prefix.messages.map { it.text })
        assertEquals(1, prefix.position)
        assertEquals("用户设定", prefix.currentSource)
        assertTrue(current.commonPrefix(listOf(first.copy(role = "user"))).messages.isEmpty())
        assertNull(current.commonPrefix(current).currentSource)
        assertNull(current.commonPrefix(current).previousSource)
        assertNull(current.commonPrefix(current.dropLast(1)).previousSource)
        assertEquals("角色设定", current.dropLast(1).commonPrefix(current).previousSource)
    }

    @Test
    fun addingOrRemovingIdentityLocatesTheMergedFragment() {
        fun parts(persona: Persona?) = PromptPlan(Role.Assistant, persona, emptyList(), "你好", emptyList()).compose().parts
        val plain = parts(null)
        val merged = parts(Persona(name = "小雨"))
        val added = merged.commonPrefix(plain)
        assertNull(added.previousSource)
        assertEquals("用户设定", added.currentSource)
        assertEquals(0, added.position)
        assertEquals(plain.first().text, added.messages.single().text)
        val removed = plain.commonPrefix(merged)
        assertEquals("用户设定", removed.previousSource)
        assertNull(removed.currentSource)
        assertEquals(-1, removed.position)
        assertEquals(plain.first().text, removed.messages.single().text)
    }

    @Test
    fun movingHistoryBoundaryIsCountedOnlyUpToTheFirstDifferentMessage() {
        val model = ChatModel("m", "s", "unknown", 8192, 1024)
        val history = PromptPart("user", "你好", "消息 1", purpose = PromptPurpose.History)
        val response = PromptPart("assistant", "好", "消息 2", purpose = PromptPurpose.History)
        val previous = listOf(history)
        val current = listOf(history, response)
        val prefix = current.commonPrefix(previous)
        assertEquals(listOf("<对话历史>", "你好"), prefix.messages.map { it.text })
        assertEquals("聊天历史", prefix.previousSource)
        assertEquals("消息 2", prefix.currentSource)
        assertEquals(1, prefix.position)
        val wire = prefix.messages.map { it.copy(purpose = PromptPurpose.Fixed) }
        assertEquals(countInput(model, wire).total - 3, prefix.estimateTokens(model))
        assertEquals(countInput(model, current).total - 3, current.commonPrefix(current).estimateTokens(model))
        assertEquals(0, previous.commonPrefix(current).position)
        assertEquals(0, previous.commonPrefix(emptyList()).estimateTokens(model))
    }

    @Test
    fun traceIdentifiesTheInputAndNeverChangesTheOutput() {
        val plan = PromptPlan(Role.Lan, Persona(name = "小雨"), path, "我们去码头吧", listOf(book))
        val plain = plan.compose()
        val debug = plan.compose(debug = true)
        assertTrue(plain.traces.isEmpty())
        assertEquals(plain.parts, debug.parts)
        val hit = debug.traces.single { it.source.endsWith("渡口地理") }
        assertEquals("本轮输入 命中「码头」", hit.reason)
        assertEquals("我们去码头吧", hit.input)
        assertEquals("渡口在东岸", debug.parts[assertNotNull(hit.position)].text)
        assertNull(debug.traces.single { it.source.endsWith("暗门") }.position)
        assertEquals(1, debug.parts.count { it.text == east.text })
        val fragments = debug.parts.fragments()
        assertEquals(listOf("角色设定", "用户设定"), fragments.take(2).map { it.source })
        for ((index, part) in debug.parts.withIndex()) {
            assertEquals(part.text, fragments.filter { it.position == index }.joinToString("") { it.text })
        }
        assertTrue(plan.compose().traces.isEmpty())
    }

    @Test
    fun derivingFromTheSamePlanSeparatesInputAndOutputChanges() {
        val local = LocalPrompt("视觉小说", "在场人物为阿岚和林舟", "分开写旁白和台词")
        val plan = PromptPlan(Role.Lan, null, path, "出发", listOf(book), local = local)
        val main = plan.compose(debug = true)
        val hit = main.traces.single { it.source.endsWith("渡口地理") }
        assertEquals("消息 1 命中「码头」", hit.reason)
        val short = plan.compose(debug = true, recent = 1, format = "只返回地名")
        val noHistory = plan.compose(debug = true, omitHistory = true)
        assertTrue(short.parts.none { it.text == east.text || it.text == local.format })
        assertTrue(short.parts.any { it.text == "只返回地名" })
        assertTrue(short.parts.any { it.text == local.scene })
        assertTrue(short.traces.any { it.reason == "替换回复格式" && it.input == local.format })
        assertTrue(noHistory.parts.any { it.text == east.text })
        assertTrue(noHistory.parts.none { it.role == "assistant" })
        assertEquals("出发", noHistory.parts.single { it.purpose == PromptPurpose.Turn }.text)
        assertEquals(main.parts, plan.compose().parts)
    }

    @Test
    fun onlyTemplatesExpandNamesAndReplacementsAreLiteral() {
        val role = Role("wave", "潮汐", "{{CHAR}}在等{{User}}", listOf("{{user}}，我是{{Char}}"), examples = "{{user}}问路")
        val persona = Persona(name = "小{{char}}", bio = "认识{{CHAR}}")
        val story = book.copy(entries = listOf(east.copy(text = "{{char}}带{{user}}回家")))
        val history = listOf(ChatMessage(1, 0, false, "{{user}}留在码头"))
        fun parts(identity: Boolean) = PromptPlan(role, persona, history, "{{char}}", listOf(story),
            PromptSettings(persona = identity)).compose().parts.map { it.text }
        assertEquals("小{{char}}，我是潮汐", role.greeting(0, persona.name))
        val shown = parts(true)
        assertContains(shown.first(), "潮汐在等小{{char}}")
        assertContains(shown.first(), "认识潮汐")
        assertEquals(listOf("示例对话：小{{char}}问路", "潮汐带小{{char}}回家", "{{user}}留在码头", "{{char}}"), shown.drop(1))
        assertEquals("潮汐带用户回家", parts(false)[2])
        assertTrue(parts(false).none { "小{{char}}" in it })
    }

    @Test
    fun previewIsReusedUntilTheActiveInputsChange() {
        val state = sampleState()
        val chat = state.current
        chat.draft = "你好"
        val original = chat.preview
        assertSame(original.parts, chat.buildPrompt())
        assertTrue(original.traces.isEmpty())
        state.selectPersona(state.library.profiles.getValue("boat").item)
        assertContains(chat.buildPrompt().first().text, "林舟")
        chat.localPrompt = LocalPrompt("旅途", "列车到站")
        assertTrue(chat.preview.parts.any { it.text == "列车到站" })
        chat.localPrompt = null
        assertTrue(chat.buildPrompt().none { it.text == "列车到站" })
        chat.draft = "再见"
        assertEquals("再见", chat.buildPrompt().last().text)
        assertEquals("你好", original.parts.last().text)
    }

    @Test
    fun developerPreferenceSurvivesRestartWithoutPersistingAnUnsentPreview() = withDatabase { path ->
        reopen(path) { state ->
            assertFalse(state.developerMode)
            state.changeDeveloperMode(true)
            val chat = state.current
            chat.draft = "当前输入"
            chat.localPrompt = LocalPrompt("剧场", "临时场景")
            assertTrue(chat.promptPlan().compose(debug = true).traces.any { it.input == "临时场景" })
        }
        reopen(path) { state ->
            assertTrue(state.developerMode)
            assertNull(state.current.lastRequest)
            assertEquals("当前输入", state.current.draft)
            assertTrue(state.current.buildPrompt().none { it.text == "临时场景" })
            state.changeDeveloperMode(false)
        }
        reopen(path) { assertFalse(it.developerMode) }
    }
}
