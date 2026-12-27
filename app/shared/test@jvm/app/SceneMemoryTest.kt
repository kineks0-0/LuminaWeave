package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.domain.character.withLocationPath
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class SceneMemoryTest {
    private val service = ChatService("s", "本地", "http://localhost", "")
    private val model = ChatModel("chat", "s", "chat", 16384, 512)
    private val calls = mutableListOf<AgentRequest>()
    private val sent = mutableListOf<List<PromptPart>>()
    private var fail = false
    private var review = false
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): AgentReply {
            calls.add(request)
            if (fail) throw ChatFailure("请求失败")
            val queries = if (review) listOf("灯塔", "告白") else listOf("灯塔")
            return AgentReply(queries.map { term ->
                AgentCall(request.tool.name, buildJsonObject {
                    put("review", review)
                    putJsonArray("memory") { add(term) }
                }, term)
            })
        }
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            sent.add(parts)
            onSent()
            onText("""<lw-reply>我还记得。</lw-reply><lw-plugin id="luminaweave.memory">{"operations":[]}</lw-plugin>""")
            return null
        }
    }

    private suspend fun setup(): Pair<AppState, Conversation> {
        val state = AppState(false, client = client)
        val chat = state.harbor()
        state.chats.add(chat)
        state.open(chat)
        state.configureModel(model.item(""), service, model)
        state.plugins.installed.add(LongTermMemory.asPackage().copy(enabled = true))
        val host = state.plugins.native
        host.select(chat.id, LongTermMemory.id)
        val log = host.log(chat)
        val a = chat.active
        assertTrue(log.append(a.messages.take(20), listOf(
            Change(null, null, "海港/东码头", "place", mapOf("name" to "东码头")),
            Change(null, null, "海港/钟楼", "place", mapOf("name" to "钟楼"))
        )))
        assertTrue(log.append(a.messages.take(63), listOf(Change(null, null, "我/往事", "event",
            mapOf("place" to "M1", "summary" to "归还银钥匙"))), evidence = MemorySource(61..62)))
        assertTrue(log.append(a.messages.take(120), listOf(Change(null, "东码头", "我/当前位置"))))
        fun stage(version: Int, range: IntRange, text: String) = MemorySummary(version, 100, range.last + 1, null, text,
            kind = SummaryKind.Stage, source = MemorySource(range))
        a.summaries.addAll(listOf(
            stage(1, 0..39, "从前一起修好了灯塔。"),
            stage(2, 40..79, "在东码头归还银钥匙。阿遥在东码头告白。"),
            MemorySummary(3, 120, 80, null, "两人开始交往。", kind = SummaryKind.Merge, dependencies = listOf(1, 2))
        ))
        return state to chat
    }

    @Test fun samePlaceReadsOnlyEventsWhileTheModelCanRecallAnOlderStage() = runBlocking {
        val (state, chat) = setup()
        val log = state.plugins.native.log(chat)
        val position = log.position(chat)
        val here = assertNotNull(chat.currentPlace(chat.active, chat.messageContext(), log.at(chat.messages)))
        assertEquals(listOf("归还银钥匙"), position.eventsAt(here.id).map { it.fact.fields["summary"] })
        val prompt = chat.promptPlan(input = "又回来了").compose().parts
        val body = prompt.joinToString { it.text }
        val guidance = prompt.single { it.purpose == PromptPurpose.Recall && "按角色实际见闻" in it.text }
        assertContains(guidance.text, "自然影响称呼、态度和选择")
        val empty = chat.promptPlan(path = chat.messages.take(1), input = "你好").compose().parts
        assertTrue(empty.none { "按角色实际见闻" in it.text })
        assertEquals(1, Regex("归还银钥匙").findAll(body).count())
        assertEquals(1, Regex("阿遥在东码头告白").findAll(body).count())
        assertFalse("修好了灯塔" in body)
        assertTrue(prompt.indexOfFirst { it.source == RelatedEvents } > prompt.indexOfLast { it.purpose == PromptPurpose.History })
        assertEquals(position.entries, log.position(chat).entries)
        val plan = chat.promptPlan(input = "回忆一下")
        val tokens = countInput(model, plan.compose().parts).total
        val small = model.copy(maxInput = tokens)
        val limited = PromptPlan(plan.input.copy(scan = plan.input.scan.copy(model = small)), plan.components).compose(true)
        assertTrue(limited.parts.none { it.source == RelatedEvents })
        assertTrue(limited.traces.any { it.source == RelatedEvents && it.position == null })
        state.library.globalScripts = listOf(RegexScript(find = "<状态>.*?</状态>", promptOnly = true))
        val filtered = chat.promptPlan(input = "又回来了").compose().parts
        assertTrue(filtered.none { "告白" in it.text || "归还银钥匙" in it.text || "仅展示" in it.text })
        chat.select(chat.branches.last())
        assertTrue(chat.promptPlan(input = "一起回东码头").compose().parts.none { "告白" in it.text })
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun theMergedAccountOfAReturnKeepsTheConfessionAndTheCurrentOwner() = runBlocking {
        val (state, chat) = setup()
        val a = chat.active
        val log = state.plugins.native.log(chat)
        log.append(a.messages.take(110), listOf(Change(null, null, "我/背包", "item",
            mapOf("name" to "银钥匙", "owner" to "阿遥"))))
        a.summaries[0] = a.summaries[0].copy(text = "从前在东码头捡到了银钥匙。")
        a.summaries[1] = a.summaries[1].copy(text = "阿遥在东码头告白，收回了银钥匙。")
        a.summaries[2] = a.summaries[2].copy(text = "东码头的约定已经兑现，银钥匙已交还阿遥。")
        val body = chat.promptPlan(input = "又回到了东码头").compose().parts.joinToString { it.text }
        assertContains(body, "银钥匙已交还阿遥")
        assertContains(body, "持有者 阿遥")
        assertContains(body, "阿遥在东码头告白")
        assertContains(body, "从前在东码头捡到了银钥匙")
        assertFalse("归还银钥匙" in body || "收回了银钥匙" in body)
        assertEquals(1, log.position(chat).eventsAt("M1").size)
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun eventsAreOnlyDeduplicatedAgainstHistoryInThePrompt() = runBlocking {
        val (state, chat) = setup()
        chat.active.summaries.clear()
        val log = state.plugins.native.log(chat)
        log.append(chat.messages.take(20), listOf(Change(null, null, "我/往事", "event",
            mapOf("place" to "M1", "summary" to "周五见。"))))
        fun parts(at: Int) = chat.promptPlan(path = chat.messages.take(at), input = "又回到东码头").compose().parts
        val early = parts(60)
        assertTrue(early.any { it.purpose == PromptPurpose.History && "周五见。" in it.text })
        assertFalse(early.any { it.purpose == PromptPurpose.Recall && "周五见。" in it.text })
        val late = parts(140)
        assertFalse(late.any { it.purpose == PromptPurpose.History && "周五见。" in it.text })
        assertTrue(late.any { it.purpose == PromptPurpose.Recall && "周五见。" in it.text })
    }

    @Test fun currentPlaceUsesTheOrdinaryPathEvenWithSlashesAndMatchingTableRows() = runBlocking {
        val (state, chat) = setup()
        val log = state.plugins.native.log(chat)
        log.append(chat.messages, listOf(
            Change("M4", null),
            Change(null, "钟楼", "/我/当前位置/"),
            Change(null, "东码头", "我/当前位置", "item")
        ))
        assertEquals("M2", chat.currentPlace(chat.active, chat.messageContext(), log.at(chat.messages))?.id)
        log.append(chat.messages, listOf(
            Change(null, "西港", "/我/当前位置/"),
            Change(null, null, table = "event", fields = mapOf("place" to "西港", "summary" to "登船"))
        ))
        val here = assertNotNull(chat.currentPlace(chat.active, chat.messageContext(), log.at(chat.messages)))
        assertEquals("西港", here.fields["name"])
        assertEquals("登船", log.position(chat).eventsAt(here.id).single().fact.fields["summary"])
    }

    @Test fun aPlannedVisitIsNotAnArrivalAndMappedLocationsFollowTheCursor() = runBlocking {
        val (state, chat) = setup()
        val host = state.plugins.native
        val log = host.log(chat)
        fun here(turn: String) = chat.currentPlace(chat.active, chat.messageContext(), log.at(chat.messages), turn)?.id
        assertEquals("M1", here("明天回到钟楼。"))
        assertEquals("M2", here("我们回到了钟楼。"))
        chat.role = chat.role.withLocationPath(listOf("当前位置"))
        fun frame(place: String) = buildJsonObject { put("当前位置", place) }
        chat.active.tavernFrames = TavernFrames(stats = mapOf(
            chat.messages[62].variableKey to frame("东码头"), chat.messages.last().variableKey to frame("钟楼")))
        assertEquals("M2", here("又回到东码头"))
        assertTrue(log.position(chat).eventsAt("M2").isEmpty())
        chat.select(chat.active, 63)
        assertEquals("M1", here(""))
        assertEquals(1, log.position(chat).eventsAt("M1").size)
        log.append(chat.messages, listOf(Change(null, null, "别处/东码头", "place", mapOf("name" to "东码头"))))
        assertNull(here(""))
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun localRecallAndAgentReuseNeverStartASeparateMemoryRequest() = runBlocking {
        val (state, chat) = setup()
        val log = state.plugins.native.log(chat)
        val before = log.at(chat.messages)
        suspend fun exchange(agent: Boolean, expected: Int) {
            state.plugins.setAgentOverride(chat, agent)
            val size = sent.size
            val assistance = calls.size
            chat.draft = "又回来了。"
            chat.send(this)
            withTimeout(5000) { while (chat.busy) delay(5) }
            chat.active.backgroundCheck?.join()
            assertEquals(size + 1, sent.size, chat.notice)
            assertEquals(assistance + expected, calls.size)
            assertTrue(sent.last().any { "阿遥在东码头告白" in it.text })
            assertEquals(before, log.at(chat.messages))
        }
        exchange(false, 0)
        assertTrue(sent.last().none { "修好了灯塔" in it.text })
        exchange(true, 1)
        assertTrue(sent.last().any { "修好了灯塔" in it.text })
        review = true
        exchange(true, 2)
        assertEquals(1, calls.last().previous.count { "修好了灯塔" in it.output.toString() })
        assertEquals(1, sent.last().count { "修好了灯塔" in it.text })
        fail = true
        exchange(true, 1)
        assertTrue(sent.last().none { "修好了灯塔" in it.text })
        assertEquals(4, sent.size)
    }
}
