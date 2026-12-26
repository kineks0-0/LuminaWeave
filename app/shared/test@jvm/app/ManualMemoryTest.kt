package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class ManualMemoryTest {
    private val service = ChatService("s", "本地", "http://localhost", "")
    private val model = ChatModel("main", "s", "chat", 8192, 512)
    private val plugin = LongTermMemory
    private val calls = mutableListOf<List<PromptPart>>()
    private val models = mutableListOf<String>()
    private fun response(operation: String = "") =
        """<lw-plugin id="${plugin.id}">{"operations":[$operation]}</lw-plugin>"""
    private var reply: suspend () -> String = { response() }
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            calls.add(parts)
            models.add(model.id)
            onSent()
            onText(reply())
            return null
        }
    }

    private suspend fun setup(): AppState {
        val state = AppState(false, client = client)
        val chat = state.harbor()
        state.chats.add(chat)
        state.open(chat)
        state.configureModel(model.item(""), service, model)
        state.plugins.installed.add(plugin.asPackage().copy(enabled = true))
        state.plugins.native.select(chat.id, plugin.id)
        return state
    }

    private fun NativeHost.pending(chat: Conversation) = pendingExtraction(chat, log(chat).position(chat))

    @Test fun backfillUsesOnlyTheChosenMessagesAndKeepsAutomaticExtractionOff() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val (a, b) = chat.branches
        val config = host.storage(plugin.id)
        val preset = chat.preset.id
        val fast = model.copy(id = "fast")
        val custom = model.copy(id = "extract")
        state.library.configs[fast.id] = fast
        state.library.configs[custom.id] = custom
        state.selectTaskModel(TaskModel.Fast.slot, fast.id)
        assertEquals(fast, host.outputModel(chat, plugin))
        config.put("model:$preset", custom.id)
        config.put("mode:$preset", OutputMode.Off.name)
        config.put("timing:$preset", Timing.Summary.name)
        config.put("judge:$preset", "true")
        val log = host.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "周五相见")))
        log.append(a.messages.take(125), listOf(Change(null, "之后才知道的秘密")))
        chat.select(a, 115)
        assertEquals(105..114, host.pending(chat))
        assertTrue(calls.isEmpty())
        host.extractMemory(chat, 110..115, client)
        host.extractMemory(chat, 111..110, client)
        assertTrue(calls.isEmpty())
        reply = { response("""{"op":"update","id":"M1","content":"周日相见"}""") }
        host.extractMemory(chat, 108..110, client)
        assertEquals(listOf(custom.id), models)
        val parts = calls.single()
        assertEquals(listOf("对话 109", "改到周日。", "对话 111"), parts.filter { it.role != "system" }.map { it.text })
        assertContains(parts.first().text, "[M1] 周五相见")
        assertTrue(parts.none { "秘密" in it.text || "lw-reply" in it.text })
        assertEquals("周日相见", log.position(chat).entries.single().fact.content)
        assertEquals(108..110, log.position(chat).entries.single().source?.range)
        assertEquals("周五相见", log.position(chat, a, 110).entries.single().fact.content)
        assertEquals("周五相见", log.position(chat, b).entries.single().fact.content)
        assertEquals(111..114, host.pending(chat))
        assertEquals(OutputMode.Off, host.mode(plugin.id, preset))
        assertEquals(Timing.Summary, host.timing(plugin.id, preset))
        assertTrue(a.summaries.isEmpty() && a.compression == null)
        assertEquals(115, chat.messages.size)
    }

    @Test fun filteredMessagesDoNotLeakOrStartAnEmptyRequest() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val branch = chat.active
        val message = branch.messages[62].withVariableCommands()
        branch.messages[62] = message
        branch.tavernFrames = TavernFrames(applied = mapOf(message.variableKey to listOf("<UpdateVariable>_.set('keys',0)</UpdateVariable>")))
        branch.messages[61] = branch.messages[61].copy(extensions = hiddenExtension(0))
        state.library.globalScripts = listOf(RegexScript(find = "<状态>.*?</状态>|收到了，谢谢。", targets = listOf(1, 2), promptOnly = true))
        chat.select(branch, 64)
        host.extractMemory(chat, 61..61, client)
        host.extractMemory(chat, 63..63, client)
        assertTrue(calls.isEmpty())
        host.extractMemory(chat, 61..63, client)
        val text = calls.single().filter { it.role != "system" }.single().text
        assertContains(text, "在东码头把银钥匙还给了阿遥")
        assertContains(text, "已归还")
        for (secret in listOf("仅展示", "openui-lang", "UpdateVariable", "收到了", "还带着")) assertFalse(secret in text)
        assertTrue(host.log(chat).at(chat.messages).isEmpty())
        assertContains(branch.extractionStatus.orEmpty(), "无变化")
    }

    @Test fun successfulEmptyResultsSurviveRestartAndOnlyCoverTheSelectedRange() = withDatabase { file ->
        reopen(file, client) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            state.configureModel(model.item(""), service, model)
            state.plugins.enableBuiltIn("memory")
            val host = state.plugins.native
            host.select(chat.id, plugin.id)
            val last = chat.messages.lastIndex
            assertTrue(last > 0)
            host.extractMemory(chat, last..last, client)
            assertEquals(last - 1, host.pending(chat)?.last, chat.active.extractionStatus)
        }
        reopen(file, client) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            val host = state.plugins.native
            assertEquals(chat.messages.lastIndex - 1, host.pending(chat)?.last)
            assertTrue(host.log(chat).at(chat.messages).isEmpty())
            assertEquals(1, calls.size)
        }
    }

    @Test fun multiBatchFailureLeavesTheUnfinishedPartPending() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val branch = chat.active
        chat.select(branch, 110)
        val small = model.copy(id = "small", maxInput = 700)
        state.library.configs[small.id] = small
        host.storage(plugin.id).put("model:${chat.preset.id}", small.id)
        branch.messages[108] = branch.messages[108].copy(text = "山".repeat(360))
        branch.messages[109] = branch.messages[109].copy(text = "海".repeat(360))
        reply = {
            if (calls.size == 1) response("""{"op":"add","content":"山海相见"}""")
            else throw ChatFailure("连接中断")
        }
        host.extractMemory(chat, 108..109, client)
        assertEquals(2, calls.size)
        assertContains(calls.last().first().text, "山海相见")
        assertTrue(calls.all { countInput(small, it).total <= small.inputLimit })
        assertEquals(109..109, host.pending(chat))
        assertEquals(109, host.log(chat).at(chat.messages).single().message)
        assertContains(branch.extractionStatus.orEmpty(), "连接中断")
        reply = { "格式不正确" }
        host.extractMemory(chat, 109..109, client)
        assertEquals(109..109, host.pending(chat))
        reply = { response() }
        host.extractMemory(chat, 109..109, client)
        assertEquals(107, host.pending(chat)?.last)
        assertEquals(4, calls.size)
    }

    @Test fun reprocessingBatchesSeesExistingRecordsOnlyThroughEachBatchEnd() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val path = chat.active.messages
        state.library.configs[model.id] = model.copy(maxInput = 700)
        path[108] = path[108].copy(text = "山".repeat(360))
        path[109] = path[109].copy(text = "海".repeat(360))
        path[110] = path[110].copy(extensions = hiddenExtension(0))
        val log = host.log(chat)
        log.append(path.take(109), listOf(Change(null, "约好去爬山")))
        log.append(path.take(110), listOf(Change(null, "后来改去看海")))
        host.extractMemory(chat, 108..110, client)
        assertEquals(2, calls.size)
        assertContains(calls.first().first().text, "[M1] 约好去爬山")
        assertTrue(calls.first().none { "看海" in it.text })
        assertContains(calls.last().first().text, "[M2] 后来改去看海")
    }

    @Test fun reprocessingReusesExistingIdsAndAnEditedMessageBecomesPendingAgain() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        reply = { response("""{"op":"add","content":"相约去海港"}""") }
        host.extractMemory(chat, 130..139, client)
        reply = { response("""{"op":"update","id":"M1","content":"相约去东港"}""") }
        host.extractMemory(chat, 130..139, client)
        assertEquals(2, calls.size)
        assertContains(calls.last().first().text, "[M1] 相约去海港")
        assertEquals("相约去东港", host.log(chat).at(chat.messages).single().content)
        assertEquals(129, host.pending(chat)?.last)
        assertTrue(chat.editMessage(chat.messages[134], "相约去西港"))
        assertEquals(134..134, host.pending(chat))
        reply = { response() }
        host.extractMemory(chat, 134..134, client)
        assertEquals(129, host.pending(chat)?.last)
    }

    @Test fun automaticDecisionsAndEmptyOperationsCountAsProcessed() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val preset = chat.preset.id
        val config = host.storage(plugin.id)
        for ((last, judge) in listOf(139 to true, 137 to false)) {
            chat.select(chat.active, last)
            config.put("judge:$preset", judge.toString())
            val path = chat.messages
            val plan = host.plan(chat, chat.active, path.dropLast(1), "", preset)
            val answer = buildJsonObject {
                if (judge) put("extract", false) else putJsonArray("operations") {}
            }
            host.completed(chat, chat.active, path, plan, mapOf(plugin.id to answer), client)
            withTimeout(5000) { while (host.pending(chat)?.last != path.lastIndex - 2) delay(10) }
        }
        chat.select(chat.active, 139)
        assertEquals(134, host.pending(chat)?.last)
        assertTrue(calls.isEmpty())
        assertTrue(host.log(chat).at(chat.messages).isEmpty())
    }

    @Test fun periodicExtractionSkipsManualWorkWithoutLosingEarlierMessages() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val path = chat.messages.toList()
        val preset = chat.preset.id
        val config = host.storage(plugin.id)
        config.put("timing:$preset", Timing.Periodic.name)
        config.put("interval:$preset", "2")
        host.storage(plugin.id, chat.id).put("begin:$preset", path[129].id.toString())
        host.extractMemory(chat, 132..134, client)
        val output = host.plan(chat, chat.active, path.dropLast(1), "", preset)
        host.completed(chat, chat.active, path, output, emptyMap(), client)
        withTimeout(5000) { while (host.pending(chat)?.last != 129) delay(10) }
        val batches = calls.map { parts -> parts.filter { it.role != "system" }.map { it.text } }
        assertEquals(listOf(132..134, 130..131, 135..139).map { batch -> batch.map { path[it].text } }, batches)
        assertEquals(Timing.Periodic, host.timing(plugin.id, preset))
    }

    @Test fun cancellationOrChangingBranchCannotCommitALateResult() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val (a, b) = chat.branches
        val started = CompletableDeferred<Unit>()
        reply = { started.complete(Unit); awaitCancellation() }
        val pending = launch { host.extractMemory(chat, 130..139, client) }
        withTimeout(5000) {
            while (!started.isCompleted && pending.isActive) yield()
            assertTrue(started.isCompleted, chat.active.extractionStatus)
            host.extractMemory(chat, 130..139, client)
            assertEquals(1, calls.size)
            a.organizing!!.cancel()
            pending.join()
        }
        assertNull(a.organizing)
        assertEquals(130..139, host.pending(chat))
        reply = {
            chat.select(b)
            response("""{"op":"add","content":"原分支的回忆"}""")
        }
        host.extractMemory(chat, 130..139, client)
        assertEquals(2, calls.size)
        assertTrue(host.log(chat).at(a.messages).isEmpty())
        assertTrue(host.log(chat).at(b.messages).isEmpty())
        assertEquals(130..139, host.pending(chat))
    }
}
