package io.github.kineks0_0.luminaweave.app.plugins.memory

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.NativeHost
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.ui.chat.BranchMemory
import java.io.ByteArrayOutputStream
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.*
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
        assertEquals((0..114).toList(), host.pending(chat))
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
        assertEquals((0..107) + (111..114), host.pending(chat))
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
        val excluded = listOf("仅展示", "openui-lang", "UpdateVariable", "收到了", "还带着")
        for (secret in excluded) assertFalse(secret in text)
        assertTrue(host.log(chat).at(chat.messages).isEmpty())
        assertContains(branch.extractionStatus.orEmpty(), "无变化")

        chat.select(branch)
        calls.clear()
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        val rebuilt = calls.flatten().filter { it.role != "system" }.map { it.text }
        assertEquals(chat.messages.size - 2, rebuilt.size)
        assertContains(rebuilt, text)
        assertTrue(rebuilt.none { body -> excluded.any { it in body } })
        assertTrue(host.pending(chat).isEmpty())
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
            assertEquals(last - 1, host.pending(chat).lastOrNull(), chat.active.extractionStatus)
        }
        reopen(file, client) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            val host = state.plugins.native
            assertEquals(chat.messages.lastIndex - 1, host.pending(chat).lastOrNull())
            assertTrue(host.log(chat).at(chat.messages).isEmpty())
            assertEquals(1, calls.size)
        }
    }

    @Test fun aSmallWindowKeepsTheMatchingIdAndUpdatesBothMessagesInOneCall() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val log = host.log(chat)
        val path = chat.active.messages
        val unrelated = "灯塔顶层的窗户朝西，傍晚可以看到海上的落日"
        log.append(path.take(20), listOf(Change(null, "我持有银钥匙"), Change(null, unrelated)))
        path[108] = path[108].copy(text = "我交还银钥匙。")
        path[109] = path[109].copy(text = "阿遥收下了。")
        val request = FieldRequest(plugin, plugin.fields().single(), OutputMode.Independent, model, facts = log.at(path).filter { it.id == "M1" })
        val limit = countInput(model, listOf(request.task(path, 108..109)).parts()).total
        state.library.configs[model.id] = model.copy(maxInput = limit)
        reply = { response("""{"op":"update","id":"M1","content":"阿遥持有银钥匙"},{"op":"delete","id":"M2"}""") }
        host.extractMemory(chat, 108..109, client)
        val parts = calls.single()
        assertEquals(limit, countInput(model, parts).total)
        assertContains(parts.first().text, "[M1]")
        assertFalse("[M2]" in parts.first().text)
        assertEquals(listOf("我交还银钥匙。", "阿遥收下了。"), parts.filter { it.role != "system" }.map { it.text })
        assertEquals(mapOf("M1" to "阿遥持有银钥匙", "M2" to unrelated), log.at(path).associate { it.id to it.content })
    }

    @Test fun automaticWritesToTheSamePathFollowTurnOrderAndKeepBothChecks() = runBlocking {
        for (returning in listOf(false, true)) for (newestFirst in listOf(false, true)) {
            val state = setup()
            val chat = state.current
            val host = state.plugins.native
            val log = host.log(chat)
            val path = chat.messages
            val initial = if (returning) listOf(Change(null, "周日", "约定"), Change(null, "车站", "我/当前位置"))
                else listOf(Change(null, "周五", "约定"))
            log.append(path.take(20), initial)
            val turns = listOf(137, 139)
            val requests = turns.associateWith { end ->
                host.plan(chat, chat.active, path.take(end - 2), "约定", chat.preset.id).fields.single { it.plugin == plugin }
            }
            for (end in if (newestFirst) turns.reversed() else turns) {
                val place = if (end == 137) "码头" else "车站"
                val day = if (end == 137) "周六" else "周日"
                val value = Json.parseToJsonElement("""{"operations":[
                    {"op":"add","path":"我/当前位置","content":"$place"},
                    {"op":"update","id":"M1","content":"$day"}
                ]}""").jsonObject
                host.saveMemory(chat, chat.messageContext(path.take(end)), requests.getValue(end), end - 2 until end, value)
                if (returning && newestFirst && end == 139) {
                    assertEquals(initial.size, log.history(log.position(chat)).revisions.size)
                }
            }
            assertEquals(mapOf("约定" to "周六", "我/当前位置" to "码头"),
                log.at(path.take(137)).associate { it.path to it.content })
            assertEquals(mapOf("约定" to "周日", "我/当前位置" to "车站"),
                log.at(path).associate { it.path to it.content })
            assertTrue(log.at(path).all { it.message == path[138].id })
            assertTrue(host.pending(chat).none { it in 135..138 })
        }
    }

    @Test fun lateAddsRespectChangesToPathsOutsideTheRecallWindow() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val log = host.log(chat)
        val path = chat.messages
        log.append(path.take(20), listOf(Change(null, "周五", "约定"), Change(null, "小林", "同伴"),
            Change(null, "钟楼", "地点")) + (1..4).map { Change(null, "物件 $it") })
        reply = {
            log.append(path.take(40), listOf(Change("M1", "周六"), Change("M2", null), Change(null, "骑车", "交通")))
            response("""{"op":"add","path":"约定","content":"周日"},{"op":"add","path":"同伴","content":"小王"},
                {"op":"add","path":"交通","content":"步行"},{"op":"add","path":"地点","content":"车站"}""")
        }
        host.extractMemory(chat, 108..109, client)
        val prompt = calls.single().joinToString { it.text }
        assertFalse(listOf("[M1]", "[M2]", "[M3]").any { it in prompt })
        assertEquals(mapOf("约定" to "周六", "交通" to "骑车", "地点" to "车站"),
            log.at(path).filter { it.path.isNotEmpty() }.associate { it.path to it.content })
        val session = host.session(plugin, chat, chat.active, path)
        assertEquals("车站", plugin.recall(session, log.available(chat.messageContext()), "接着说").first().content)
    }

    @Test fun multiBatchFailureLeavesTheUnfinishedPartPending() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val branch = chat.active
        chat.select(branch, 110)
        branch.messages[108] = branch.messages[108].copy(text = "山".repeat(360))
        branch.messages[109] = branch.messages[109].copy(text = "海".repeat(360))
        val limit = model.memoryBatchLimit(branch.messages[108].text, branch.messages[109].text, "山海相见")
        val small = model.copy(id = "small", maxInput = limit)
        state.library.configs[small.id] = small
        host.storage(plugin.id).put("model:${chat.preset.id}", small.id)
        reply = {
            if (calls.size == 1) response("""{"op":"add","content":"山海相见"}""")
            else throw ChatFailure("连接中断")
        }
        host.extractMemory(chat, 108..109, client)
        assertEquals(2, calls.size)
        assertContains(calls.last().first().text, "山海相见")
        assertTrue(calls.all { countInput(small, it).total <= small.inputLimit })
        assertEquals((0..107) + 109, host.pending(chat))
        assertEquals(109, host.log(chat).at(chat.messages).single().message)
        assertContains(branch.extractionStatus.orEmpty(), "连接中断")
        reply = { "格式不正确" }
        host.extractMemory(chat, 109..109, client)
        assertEquals((0..107) + 109, host.pending(chat))
        reply = { response() }
        host.extractMemory(chat, 109..109, client)
        assertEquals(107, host.pending(chat).lastOrNull())
        assertEquals(4, calls.size)
    }

    @Test fun reprocessingBatchesSeesExistingRecordsOnlyThroughEachBatchEnd() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val path = chat.active.messages
        path[108] = path[108].copy(text = "山".repeat(360))
        path[109] = path[109].copy(text = "海".repeat(360))
        path[110] = path[110].copy(extensions = hiddenExtension(0))
        val limit = model.memoryBatchLimit(path[108].text, path[109].text, "约好去爬山", "后来改去看海")
        state.library.configs[model.id] = model.copy(maxInput = limit)
        val log = host.log(chat)
        log.append(path.take(109), listOf(Change(null, "约好去爬山")))
        log.append(path.take(110), listOf(Change(null, "后来改去看海")))
        host.extractMemory(chat, 108..110, client)
        assertEquals(2, calls.size)
        assertContains(calls.first().first().text, "[M1] 约好去爬山")
        assertTrue(calls.first().none { "看海" in it.text })
        assertContains(calls.last().first().text, "[M2] 后来改去看海")
        assertTrue(calls.all { countInput(model, it).total <= limit })
        assertTrue(calls.all { plugin.fields().single().instruction in it.last().text })
        assertTrue(calls.flatten().none { "按角色实际见闻" in it.text })
    }

    @Test fun updatesSkipCheckedMessagesAndIncludeEditsAgain() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        reply = { response("""{"op":"add","content":"相约去海港"}""") }
        host.extractMemory(chat, 130..139, client)
        host.extractMemory(chat, 130..139, client)
        assertEquals(1, calls.size)
        assertEquals("相约去海港", host.log(chat).at(chat.messages).single().content)
        assertEquals(129, host.pending(chat).lastOrNull())
        assertTrue(chat.editMessage(chat.messages[134], "相约去西港"))
        assertEquals((0..129) + 134, host.pending(chat))
        reply = { response() }
        host.extractMemory(chat, 130..139, client)
        assertEquals(listOf("相约去西港"), calls.last().filter { it.role != "system" }.map { it.text })
        assertEquals(129, host.pending(chat).lastOrNull())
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
            withTimeout(5000) { while (host.pending(chat).lastOrNull() != path.lastIndex - 2) delay(10) }
        }
        chat.select(chat.active, 139)
        assertEquals(134, host.pending(chat).lastOrNull())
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
        withTimeout(5000) { while (host.pending(chat).lastOrNull() != 129) delay(10) }
        val batches = calls.map { parts -> parts.filter { it.role != "system" }.map { it.text } }
        assertEquals(listOf(132..134, 130..131, 135..139).map { batch -> batch.map { path[it].text } }, batches)
        assertEquals(Timing.Periodic, host.timing(plugin.id, preset))
    }

    @Test fun rebuildIgnoresOldInputsAndOnlyChangesTheSelectedBranch() = runBlocking {
        val state = setup()
        val chat = state.current
        val (main, other) = chat.branches
        val host = state.plugins.native
        val log = host.log(chat)
        val summary = MemorySummary(1, 100, 80, null, "不应混入的摘要")
        main.summaries.add(summary)
        log.append(main.messages.take(20), listOf(Change(null, "手改约定")))
        val progress = host.storage(plugin.id, chat.id)
        progress.markChecked(main.messages, main.messages.indices)
        main.messages[104] = main.messages[104].copy(extensions = hiddenExtension(0))
        assertTrue(host.pending(chat).isEmpty())
        val otherPending = host.pendingExtraction(chat, log.position(chat, other))
        chat.select(main, 60)
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        chat.select(main)
        host.extractMemory(chat, 10..20, client, rebuild = true)
        assertTrue(calls.isEmpty())
        reply = {
            if (calls.size == 1) response("""{"op":"add","table":"place","fields":{"name":"新港口"}}""")
            else response("""{"op":"add","content":"新的约定"}""")
        }
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        assertEquals(2, calls.size, main.extractionStatus)
        assertTrue(calls.all { plugin.fields().single().instruction in it.last().text })
        assertTrue(calls.flatten().none { "手改约定" in it.text || "不应混入的摘要" in it.text || "对话 105" in it.text })
        assertEquals(139, calls.flatten().count { it.role != "system" })
        assertContains(calls.last().first().text, "新港口")
        assertEquals(listOf(summary), main.summaries.toList())
        assertEquals("新港口", host.session(plugin, chat, main, main.messages).table("place")!!.rows.single().fact.fields["name"])
        assertEquals(listOf("新港口", "新的约定"), log.available(chat.messageContext()).map { it.content })
        assertEquals("手改约定", log.position(chat, other).entries.single().fact.content)
        assertEquals(otherPending, host.pendingExtraction(chat, log.position(chat, other)))
        assertTrue(BranchMemory(chat, log, main, 140, other).facts.none { it.shared != null })
        assertTrue(host.pending(chat).isEmpty())
        val message = TavernRow(null, buildJsonObject { put("text", "新支线"); put("role", "user") })
        assertTrue(chat.saveCardRows(110, listOf(message)) { _, _ -> null })
        val fork = chat.active
        assertEquals("新港口", log.position(chat).entries.single().fact.content)
        assertNull(fork.previousMemoryVersion)
        chat.select(main)
        host.restoreMemory(chat)
        assertEquals("手改约定", log.position(chat).entries.single().fact.content)
        assertEquals("新港口", log.position(chat, fork).entries.single().fact.content)
        assertEquals(2, calls.size)
    }

    @Test fun anEmptyRebuildStillOwnsItsProgressAndRestoresThePreviousBatch() = runBlocking {
        val state = setup()
        val host = state.plugins.native
        val chat = state.current
        val (a, b) = chat.branches
        val log = host.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "旧记录")))
        val storage = host.storage(plugin.id, chat.id)
        storage.markChecked(chat.messages, 0..19)
        val before = host.pending(chat)
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        assertTrue(log.position(chat).entries.isEmpty())
        assertTrue(host.pending(chat).isEmpty())
        assertEquals(before, host.pendingExtraction(chat, log.position(chat, b)))
        assertEquals(1, log.position(chat, a, 20).references)
        val emptyVersion = a.memoryVersion
        reply = { response("""{"op":"add","content":"重建后新增"}""") }
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        assertEquals(emptyVersion, a.previousMemoryVersion)
        assertEquals("重建后新增", log.position(chat).entries.single().fact.content)
        host.restoreMemory(chat)
        assertEquals(emptyVersion, a.memoryVersion)
        assertTrue(log.position(chat).entries.isEmpty())
        assertTrue(host.pending(chat).isEmpty())
        assertEquals("旧记录", log.position(chat, b).entries.single().fact.content)
        assertEquals(2, calls.size)
    }

    @Test fun interruptedRebuildNeverPublishesPartialResults() = runBlocking {
        val state = setup()
        val chat = state.current
        val host = state.plugins.native
        val log = host.log(chat)
        log.append(chat.messages.take(20), listOf(Change(null, "保留旧版")))
        chat.active.messages[89] = chat.messages[89].copy(extensions = hiddenExtension(0))
        val before = host.pending(chat)
        val started = CompletableDeferred<Unit>()
        reply = {
            if (calls.size % 2 == 1) response("""{"op":"add","content":"临时结果"}""")
            else if (calls.size == 2) throw ChatFailure("中断")
            else { started.complete(Unit); awaitCancellation() }
        }
        host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
        assertEquals("中断", chat.active.extractionStatus)
        assertEquals(before, host.pending(chat))
        val job = launch { host.extractMemory(chat, chat.messages.indices, client, rebuild = true) }
        withTimeout(5000) { started.await() }
        job.cancelAndJoin()
        assertEquals("保留旧版", log.position(chat).entries.single().fact.content)
        assertNull(chat.active.previousMemoryVersion)
        assertEquals(before, host.pending(chat))
    }

    @Test fun rebuiltProgressAndBackupSurviveRestartAndSingleChatExport() = withDatabase { file ->
        val bytes = ByteArrayOutputStream()
        reopen(file, client) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            state.configureModel(model.item(""), service, model)
            state.plugins.enableBuiltIn("memory")
            val host = state.plugins.native
            host.select(chat.id, plugin.id)
            host.log(chat).append(chat.messages.take(1), listOf(Change(null, "旧约定")))
            host.storage(plugin.id, chat.id).markChecked(chat.messages, chat.messages.indices)
            reply = { response("""{"op":"add","content":"新约定"}""") }
            host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
            assertEquals(0, chat.active.previousMemoryVersion, chat.active.extractionStatus)
            val selected = mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title))
            assertTrue(state.exportData(selected, bytes, singleChat = true))
        }
        val backup = DataBackup { bytes.toByteArray().inputStream() }
        reopen("$file.copy", client) { assertTrue(it.importData(backup, backup.options, singleChat = true)) }
        for (path in listOf(file, "$file.copy")) {
            reopen(path, client) { state ->
                val chat = state.chats.first { it.title == "东岸来信" }
                state.open(chat)
                state.plugins.enableBuiltIn("memory")
                val host = state.plugins.native
                host.select(chat.id, plugin.id)
                assertEquals("新约定", host.log(chat).position(chat).entries.single().fact.content)
                assertTrue(host.pending(chat).isEmpty())
                assertTrue(chat.editMessage(chat.messages.last(), "修正原文"))
                host.restoreMemory(chat)
                assertEquals("旧约定", host.log(chat).position(chat).entries.single().fact.content)
                assertEquals(listOf(chat.messages.lastIndex), host.pending(chat))
                assertNull(chat.active.previousMemoryVersion)
            }
            reopen(path, client) { state ->
                val chat = state.chats.first { it.title == "东岸来信" }
                state.open(chat)
                assertEquals("旧约定", state.plugins.native.log(chat).position(chat).entries.single().fact.content)
            }
        }
        assertEquals(1, calls.size)
    }

    @Test fun failureSwitchingVersionsRollsBackRowsAndProgress() = withDatabase { file ->
        BundledSQLiteDriver().open(file).use {
            it.execSQL("CREATE TRIGGER reject_version BEFORE UPDATE OF memoryVersion ON branch BEGIN SELECT RAISE(ABORT,'reject version'); END")
        }
        reopen(file, client) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            state.configureModel(model.item(""), service, model)
            state.plugins.enableBuiltIn("memory")
            val host = state.plugins.native
            host.select(chat.id, plugin.id)
            reply = { response("""{"op":"add","content":"未保存"}""") }
            host.extractMemory(chat, chat.messages.indices, client, rebuild = true)
            assertContains(chat.active.extractionStatus.orEmpty(), "保存失败")
            assertEquals(0, chat.active.memoryVersion)
        }
        BundledSQLiteDriver().open(file).use { db ->
            for (query in listOf("SELECT 1 FROM memory_operation WHERE memoryVersion>0",
                "SELECT 1 FROM native_data WHERE plugin LIKE 'memory:%'")) {
                db.prepare(query).use { assertFalse(it.step()) }
            }
        }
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
        assertEquals((0..139).toList(), host.pending(chat))
        reply = {
            chat.select(b)
            response("""{"op":"add","content":"原分支的回忆"}""")
        }
        host.extractMemory(chat, 130..139, client)
        assertEquals(2, calls.size)
        assertTrue(host.log(chat).at(a.messages).isEmpty())
        assertTrue(host.log(chat).at(b.messages).isEmpty())
        assertEquals((0..139).toList(), host.pending(chat))
    }
}
