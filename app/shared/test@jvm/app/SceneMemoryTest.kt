package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.memory.currentPlace
import io.github.kineks0_0.luminaweave.app.plugins.memory.previewRecall
import io.github.kineks0_0.luminaweave.domain.character.withLocationPath
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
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

    @Test fun previewUsesTheSameOrderWithoutSendingOrChangingTheDraft() = runBlocking {
        val (state, chat) = setup()
        val host = state.plugins.native
        val log = host.log(chat)
        chat.select(chat.active, 10)
        chat.draft = "原有草稿"
        state.plugins.setAgentOverride(chat, true)
        log.append(chat.messages.take(8), listOf(
            Change(null, "白帆", "我/暗号"), Change(null, "蓝伞", "行李"),
            Change(null, "那段对话", "来信"), Change(null, "红灯"), Change(null, "小船"),
            Change(null, "飞鸟"), Change(null, "月色")
        ))
        val before = log.position(chat)
        val question = "还记得暗号吗"
        val plan = chat.promptPlan(input = question)
        val preview = host.previewRecall(chat, question)
        assertEquals(plan.input.local!!.output!!.recalled.map { it.id }, preview.included.map { it.id })
        assertContains(preview.skipped, "聊天辅助")
        assertEquals(listOf("那段对话", "白帆", "月色", "飞鸟", "小船", "红灯"), preview.included.map { it.content })
        assertEquals("上文「对话」", preview.included.first().reason)
        assertEquals("本轮「暗号」", preview.included[1].reason)
        assertTrue(preview.included.takeLast(4).all { it.reason == "最近补入" })
        assertEquals("蓝伞", preview.omitted.single().content)
        assertEquals("未匹配", preview.omitted.single().reason)
        assertEquals(before, log.position(chat))
        assertEquals(10, chat.historyPosition)
        assertEquals("原有草稿", chat.draft)
        assertNull(chat.lastRequest)
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun previewSeparatesOverflowFromNoMatchAndUsesTheFilteredTurn() = runBlocking {
        val (state, chat) = setup()
        chat.select(chat.active, 10)
        val host = state.plugins.native
        host.log(chat).append(chat.messages, (1..26).map { Change(null, "白帆", "船队/$it") })
        state.library.globalScripts = listOf(RegexScript(find = "暗号", replace = "白帆", targets = listOf(1), promptOnly = true),
            RegexScript(find = "消失", targets = listOf(1), promptOnly = true))
        val preview = host.previewRecall(chat, "暗号")
        // 上文“对话 10”让第 10 条同时匹配两个词，其余同分时按最近写入排序。
        assertEquals((listOf(10) + (26 downTo 3).filterNot { it == 10 }).map { "船队/$it" }, preview.included.map { it.title })
        assertEquals("本轮「白帆」 · 上文「10」", preview.included.first().reason)
        assertTrue(preview.included.drop(1).all { it.reason == "本轮「白帆」" })
        assertEquals(2, preview.omitted.size)
        assertTrue(preview.omitted.all { "超出 24 条上限" in it.reason })
        val empty = host.previewRecall(chat, "消失")
        assertEquals("本轮输入经过滤后为空", empty.notice)
        assertTrue(empty.included.isEmpty() && empty.omitted.isEmpty())
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun previewOmitsUnavailableSourcesFromEveryGroup() = runBlocking {
        val (state, chat) = setup()
        val (a, b) = chat.branches
        val host = state.plugins.native
        val log = host.log(chat)
        log.append(a.messages.take(119), listOf(Change(null, "未来约定", "我/约定")))
        log.append(b.messages.take(119), listOf(Change(null, "另一条约定", "我/约定")))
        log.append(a.messages.take(50), listOf(Change(null, "其他版本", "约定")), version = 1)
        chat.select(a, 70)
        log.append(chat.messages.take(63), listOf(Change(null, "白帆", "暗号")), evidence = MemorySource(61..62))
        log.append(chat.messages.take(69), listOf(Change(null, "青鸟", "暗号")))
        val history = log.history(log.position(chat))
        assertTrue(log.restore(chat, history, history.versions("暗号").last()))
        val visible = host.previewRecall(chat, "银钥匙和暗号")
        assertTrue(visible.included.any { "归还银钥匙" in it.content })
        assertEquals("白帆", visible.included.single { it.title == "暗号" }.content)
        state.library.globalScripts = listOf(RegexScript(find = "<状态>.*?</状态>", promptOnly = true))
        val filtered = host.previewRecall(chat, "银钥匙和约定")
        assertEquals(setOf("M1", "M2"), filtered.included.map { it.id }.toSet())
        assertTrue(filtered.inHistory.isEmpty() && filtered.omitted.isEmpty())
        state.library.globalScripts = emptyList()
        a.messages[62] = a.messages[62].copy(extensions = hiddenExtension(0))
        val hidden = host.previewRecall(chat, "银钥匙和暗号")
        assertEquals(filtered, hidden)
        chat.select(b)
        val sibling = host.previewRecall(chat, "约定")
        assertTrue(sibling.included.any { it.content == "另一条约定" })
        assertFalse("未来约定" in sibling.toString())
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun previewJumpsToTheFirstIncludedMessageInEachSource() = runBlocking {
        val (state, chat) = setup()
        val branch = chat.active
        branch.messages[40] = branch.messages[40].copy(extensions = hiddenExtension(0))
        state.library.globalScripts = listOf(RegexScript(find = "^对话 42$", targets = listOf(1), promptOnly = true))
        val context = chat.messageContext()
        branch.summaries[1] = branch.summaries[1].copy(source = context.source(40..79))
        val host = state.plugins.native
        host.log(chat).append(chat.messages.take(43), listOf(Change(null, "白帆", "暗号")),
            evidence = context.source(40..42))
        val preview = host.previewRecall(chat, "东码头的暗号")
        assertEquals(42, preview.included.single { it.title == "暗号" }.source)
        assertEquals(42, preview.included.single { it.id == null }.source)
        assertTrue(sent.isEmpty() && calls.isEmpty())
    }

    @Test fun previewExplainsPlaceAssociationsHistoryAndTheFinalExcerptBudget() = runBlocking {
        val (state, chat) = setup()
        val host = state.plugins.native
        val question = "又回来了"
        val preview = host.previewRecall(chat, question)
        assertContains(preview.included.single { it.id == "M1" }.reason, "当前地点「东码头」")
        assertContains(preview.included.single { it.id == "M3" }.reason, "关联场所「东码头」")
        assertContains(preview.included.single { it.id == "M3" }.content, "场所 东码头")
        val direct = host.previewRecall(chat, "东码头见")
        assertEquals("本轮「东码头」", direct.included.single { it.id == "M1" }.reason)
        val excerpt = preview.included.last()
        assertNull(excerpt.id)
        assertContains(excerpt.content, "阿遥在东码头告白")
        assertEquals("当前地点「东码头」 · 只读", excerpt.reason)
        assertEquals(40, excerpt.source)
        val quote = host.previewRecall(chat, "东码头那时的原话")
        assertEquals(listOf(62, 63), quote.included.filter { it.id == null }.map { it.source })
        assertEquals("相邻原文 · 只读", quote.included.last().reason)
        val tokens = countInput(model, chat.promptPlan(input = question).compose().parts).total
        state.library.configs[model.id] = model.copy(maxInput = tokens)
        val limited = host.previewRecall(chat, question)
        assertEquals(preview.included.dropLast(1), limited.included)
        assertEquals(excerpt.copy(reason = "输入预算不足"), limited.omitted.single())
        state.library.configs[model.id] = model
        chat.active.summaries[2] = chat.active.summaries[2].copy(text = "归还银钥匙")
        val covered = host.previewRecall(chat, question)
        assertEquals("M3", covered.inHistory.single().id)
        assertContains(covered.inHistory.single().reason, "阶段概述")
        assertTrue(covered.included.none { it.id == "M3" })
        chat.select(chat.active, 60)
        host.log(chat).append(chat.messages.take(20), listOf(Change(null, "周五见。", table = "event")))
        assertEquals("近期原文", host.previewRecall(chat, "周五").inHistory.single().reason)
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
