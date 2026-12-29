package io.github.kineks0_0.luminaweave.app.summary

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageBody
import io.github.kineks0_0.luminaweave.domain.chat.MessagePage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernMessageOwner
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.messageContext
import io.github.kineks0_0.luminaweave.domain.chat.recentContext
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class SummaryIntegrationTest {
    private val service = ChatService("s", "本地", "http://localhost", "")
    private val chatModel = ChatModel("m", service.id, "local", 8512, 512)
    private val batches = mutableListOf<List<PromptPart>>()
    private val requests = mutableListOf<List<PromptPart>>()
    private val replyEfforts = mutableListOf<Effort?>()
    private val started = CompletableDeferred<Unit>()
    private var gate: CompletableDeferred<Unit>? = null
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit,
            effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            onSent()
            if (parts.any { it.source == "压缩指令" }) {
                batches.add(parts)
                started.complete(Unit)
                gate?.await()
                if (model.id == "limited" && batches.size == 2) throw ChatFailure("不可用")
                onText("摘要${batches.size}")
            } else {
                replyEfforts.add(effort)
                requests.add(parts)
                onText("回复${requests.size}")
            }
            return null
        }
    }

    private fun AppState.setup(limit: Int = 100, keep: Int = 20): Conversation {
        start(Role.Assistant)
        current.rename("验收")
        configureModel(LibraryItem(chatModel.id, Kind.Model, "本地"), service, chatModel)
        updatePreset(current.preset, PromptSettings(historyLimit = limit).copy(keepRecent = keep))
        return current
    }

    private suspend fun CoroutineScope.exchange(chat: Conversation, text: String) {
        chat.draft = text
        chat.send(this)
        withTimeout(3000) { while (chat.busy) delay(1) }
        chat.active.backgroundCheck?.join()
    }

    @Test
    fun draftBudgetWaitsForStableInputAndPreparesHistoryOffThread() = runBlocking {
        val state = AppState(false, client = client)
        state.plugins.enableTavern(false)
        val chat = state.setup()
        val caller = Thread.currentThread()
        val read = CompletableDeferred<Thread>()
        val page = object : MessagePage {
            override val loaded = true
            override fun body(id: Int): MessageBody {
                read.complete(Thread.currentThread())
                return MessageBody("历史正文", emptyMap())
            }
            override suspend fun preload() = Unit
            override fun release() = Unit
        }
        chat.active.messages.add(ChatMessage(1, 0, false, null, false, 0, page, null, null))
        chat.draft = "旧草稿"
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            chat.draftBudget(chat.draft, chatModel, chatModel).first()
        }
        delay(50)
        assertFalse(read.isCompleted)
        chat.draft = "新的草稿"
        assertNull(old.await())
        assertFalse(read.isCompleted)
        val budget = assertNotNull(chat.draftBudget(chat.draft, chatModel, chatModel).first())
        assertNotSame(caller, withTimeout(3000) { read.await() })
        assertEquals(countInput(chatModel, chat.preview.parts), budget.tokens)
    }

    @Test
    fun checkingSummarySourcesFiltersColdMessagesOffTheCallerThread() = runBlocking {
        val state = AppState(false, client = client)
        state.plugins.enableTavern(false)
        val chat = state.setup()
        val thread = Thread.currentThread()
        val firstRead = CompletableDeferred<Thread>()
        val page = object : MessagePage {
            val body = MessageBody("正文", emptyMap())
            override val loaded get() = firstRead.isCompleted
            override fun body(id: Int): MessageBody {
                firstRead.complete(Thread.currentThread())
                return body
            }
            override suspend fun preload() = Unit
            override fun release() = Unit
        }
        val branch = chat.active
        branch.messages.clear()
        branch.messages.add(ChatMessage(1, 0, false, null, false, 0, page, null, null, pagedHidden = false))
        branch.summaries.add(MemorySummary(1, 1, 1, null, "摘要"))
        chat.library.globalScripts = listOf(RegexScript(find = "旁白"))
        chat.compress(this, 20)
        branch.backgroundCheck?.join()
        assertTrue(firstRead.isCompleted)
        assertNotSame(thread, firstRead.await())
        assertNull(branch.compression)
    }

    @Test
    fun manualCompressionPreviewsTheActualBoundaryWithoutChangingThePreset() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        val branch = chat.active
        branch.messages.clear()
        branch.messages.addAll((1..61).map { ChatMessage(it, it - 1, it % 2 == 1, "对话 $it") })
        chat.select(branch, 8)
        assertEquals(listOf(0, 8), chat.compressionRanges().map { it.compress })
        chat.compress(this, 20)
        branch.backgroundCheck?.join()
        assertNull(branch.compression)
        assertTrue(batches.isEmpty())
        chat.select(branch, 60)
        assertEquals(listOf(40 to 20, 50 to 10, 60 to 0), chat.compressionRanges().map { it.compress to it.keep })
        chat.select(branch)
        val options = chat.compressionRanges()
        assertEquals(listOf(40, 50, 60), options.map { it.compress })
        assertTrue(batches.isEmpty())
        chat.compress(this, options[1].target)
        branch.backgroundCheck?.join()
        branch.compression?.result?.await()
        assertEquals(50, chat.summary?.covered)
        assertTrue(batches.single().none { it.text == "对话 61" })
        assertEquals(20, state.library.settingsFor(chat.preset).keepRecent)
        assertEquals(listOf(0, 10), chat.compressionRanges().map { it.compress })
    }

    @Test
    fun updatingSharedHistoryOnlyRetiresSummariesThatCoverTheEdit() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.setup()
            exchange(chat, "旧约定")
            exchange(chat, "中段")
            val original = chat.active
            assertTrue(chat.memory.compress(this, original, 4, 2, null, chatModel).await())
            exchange(chat, "尾声")
            assertTrue(chat.memory.compress(this, original, 6, 4, chat.summary, chatModel).await())
            chat.select(original, original.messages[3].id)
            exchange(chat, "岔路")
            assertEquals(2, chat.affectedMemories(chat.messages[0]))
            assertEquals(1, chat.affectedMemories(chat.messages[2]))
            assertEquals(0, chat.affectedMemories(chat.messages[4]))
            assertTrue(chat.editMessage(chat.messages[0], "只改正文"))
            assertEquals("摘要2", original.summaryAt(6)?.text)
            assertEquals("摘要1", chat.summary?.text)
            assertTrue(chat.editMessage(chat.messages[2], "新中段", updateMemory = true))
            assertEquals("摘要1", original.summaryAt(6)?.text)
            assertEquals(listOf(false, true), original.summaries.map { it.stale })
            assertEquals(0, chat.affectedMemories(chat.messages[2]))
            assertTrue(chat.memory.edit(chat.active, 6, assertNotNull(chat.summary), "分支手动摘要"))
            assertTrue(chat.editMessage(chat.messages[0], "新约定", updateMemory = true))
            assertTrue(chat.branches.all { branch -> branch.summaries.all { it.stale } })
            assertEquals(2, batches.size)
            assertNull(chat.summary)
        }
        reopen(path, client) { state ->
            val chat = state.current
            assertEquals("分支手动摘要", chat.active.summaries.last().text)
            for (branch in chat.branches) {
                chat.select(branch)
                assertNull(chat.summary)
                assertTrue(chat.preview.parts.none { it.purpose == PromptPurpose.Summary })
                assertTrue(chat.preview.parts.any { it.text == "新约定" })
            }
            chat.compress(this, 2)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            assertEquals("摘要3", chat.summary?.text)
            assertTrue(batches.last().any { "新约定" in it.text })
            assertTrue(batches.last().none { "旧约定" in it.text || it.purpose == PromptPurpose.Summary })
            assertNull(chat.branches.first().summaryAt(6))
        }
    }

    @Test
    fun editingDuringCompressionCancelsWorkBasedOnOldSummary() = runBlocking {
        val chat = AppState(false, client = client).setup()
        exchange(chat, "旧约定")
        assertTrue(chat.memory.compress(this, chat.active, 2, 2, null, chatModel).await())
        exchange(chat, "后续")
        gate = CompletableDeferred()
        val pending = chat.memory.compress(this, chat.active, 4, 4, chat.summary, chatModel)
        withTimeout(3000) { while (batches.size < 2) yield() }
        assertTrue(chat.editMessage(chat.messages.first(), "新约定", updateMemory = true))
        gate!!.complete(Unit)
        pending.join()
        assertTrue(pending.isCancelled)
        assertNull(chat.active.compression)
        assertNull(chat.summary)
        assertTrue(chat.active.summaries.single().stale)
    }

    @Test
    fun migrationKeepsOldSummaryAndFailedSaveRollsBackBothChanges() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.setup()
            exchange(chat, "原约定")
            assertTrue(chat.memory.compress(this, chat.active, 2, 2, null, chatModel).await())
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE chat_summary DROP COLUMN stale")
            db.execSQL("PRAGMA user_version = 24")
            db.execSQL("""CREATE TRIGGER reject_edit BEFORE UPDATE OF body ON message
                BEGIN SELECT RAISE(ABORT, 'reject edit'); END""")
        }
        reopen(path, client) { state ->
            val chat = state.current
            assertFalse(chat.editMessage(chat.messages.first(), "未保存", updateMemory = true))
            assertEquals("摘要1", chat.summary?.text)
            assertEquals("原约定", chat.messages.first().text)
        }
        reopen(path, client) { state ->
            assertEquals("摘要1", state.current.summary?.text)
            assertEquals("原约定", state.current.messages.first().text)
        }
    }

    @Test
    fun filterBeforeTruncationAndBatchingKeepsTheVisibleDepth() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        val secret = "<状态>" + "雨".repeat(1500) + "仅展示</状态>"
        val path = listOf(
            ChatMessage(1, 0, false, "钥匙$secret"),
            ChatMessage(2, 1, false, "隐藏", extensions = hiddenExtension(0)),
            ChatMessage(3, 2, true, "出发$secret")
        )
        chat.active.messages.addAll(path)
        state.library.globalScripts = listOf(
            RegexScript(find = "<状态>.*?</状态>", targets = listOf(1, 2), promptOnly = true),
            RegexScript(find = "钥匙", replace = "银钥匙", minDepth = 1, maxDepth = 1, promptOnly = true),
            RegexScript(find = "出发", replace = "启程", targets = listOf(1), markdownOnly = true)
        )
        val input = chat.promptPlan(input = "").input
        assertEquals("出发", input.promptTurn)
        assertEquals(listOf("银钥匙"), input.promptHistory)
        val context = input.recentContext().toString()
        assertTrue("银钥匙" in context && "出发" in context)
        assertTrue("仅展示" !in context && "隐藏" !in context)
        assertEquals("启程$secret", chat.displayText(path.last(), 0))
        assertEquals("钥匙$secret", chat.messages.first().text)
        assertEquals("银钥匙", chat.messageContext().prompt(0))
        chat.predict("", this, true)
        chat.predict("去$secret", this, true)
        assertEquals(2, requests.size)
        assertTrue(requests.flatten().none { "仅展示" in it.text || "隐藏" in it.text })
        assertTrue(chat.memory.compress(this, chat.active, 3, 1, null, chatModel).await())
        assertTrue(batches.single().any { "银钥匙" in it.text })
        assertTrue(batches.single().none { "仅展示" in it.text || "出发" in it.text })
    }

    @Test
    fun aPreviouslySentSnapshotCannotRestoreFilteredContent() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        exchange(chat, "出发<状态>阵雨</状态>")
        assertTrue(chat.lastRequest!!.parts.any { "阵雨" in it.text })
        state.library.globalScripts = listOf(RegexScript(find = "<状态>.*?</状态>", targets = listOf(1), promptOnly = true))
        assertTrue(chat.memory.compress(this, chat.active, 2, 2, null, chatModel).await())
        assertTrue(batches.single().any { "出发" in it.text })
        assertTrue(batches.single().none { "阵雨" in it.text })
    }

    @Test
    fun hiddenRowsAreSkippedInTitlesPredictionAndCompressionWithoutMovingCoverage() = runBlocking {
        val state = AppState(false, client = client)
        val hidden = ChatMessage(1, 0, true, "隐秘灯塔", extensions = hiddenExtension(0))
        val visible = ChatMessage(2, 1, false, "公开开场")
        val chat = state.createChat(Role.Assistant, "", "", listOf(Branch(1, listOf(hidden, visible))))
        state.configureModel(LibraryItem(chatModel.id, Kind.Model, "本地"), service, chatModel)
        state.library.models[chat.id] = chatModel.id
        exchange(chat, "公开约定")
        chat.predict("", this, true)
        chat.predict("几点", this, true)
        assertTrue(requests.any { parts -> parts.any { "用户：公开约定" in it.text } })
        assertTrue(requests.flatten().none { "隐秘灯塔" in it.text })
        assertTrue(chat.saveExtension(visible.id, TavernMessageOwner, hiddenExtension(0).getValue(TavernMessageOwner)))
        chat.compress(this, 1)
        chat.active.backgroundCheck?.join()
        chat.active.compression?.result?.await()
        assertEquals(3, chat.summary?.covered)
        assertTrue(batches.single().any { "公开约定" in it.text })
        assertTrue(batches.single().none { "隐秘灯塔" in it.text || "公开开场" in it.text || "回复1" in it.text })
        assertEquals(1, chat.draftPlan.input.history.size)
    }

    @Test
    fun hiddenReplyCannotBeAppendedToASnapshotAndHiddenOnlyHistoryDoesNotSend() = runBlocking {
        val chat = AppState(false, client = client).setup()
        exchange(chat, "公开问题")
        val hidden = hiddenExtension(0).getValue(TavernMessageOwner)
        assertTrue(chat.saveExtension(chat.messages.last().id, TavernMessageOwner, hidden))
        assertTrue(chat.memory.compress(this, chat.active, 2, 2, null, chatModel).await())
        assertTrue(batches.single().any { "公开问题" in it.text })
        assertTrue(batches.single().none { "回复1" in it.text })
        assertTrue(chat.saveExtension(chat.messages.first().id, TavernMessageOwner, hidden))
        assertFalse(chat.memory.compress(this, chat.active, 2, 2, null, chatModel).await())
        assertEquals(1, batches.size)
        assertEquals(1, chat.active.summaries.size)
    }

    @Test
    fun incrementalHistorySurvivesReplayForkAndEdit() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.setup()
            repeat(50) { exchange(chat, "输入${it + 1}") }
            chat.active.compression?.result?.await()
            assertEquals(80, chat.summary?.covered)
            assertEquals(requests.last().filterNot { it.purpose == PromptPurpose.Format }.dropLast(19), batches.single().dropLast(1))
            assertEquals("回复40", batches.single()[batches.single().lastIndex - 1].text)
            repeat(20) { exchange(chat, "输入${it + 51}") }
            chat.draft = "留到下轮"
            val snapshot = chat.lastRequest
            chat.compress(this, 20)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            assertEquals(snapshot, chat.lastRequest)
            assertEquals(listOf(100, 140), chat.active.summaries.map { it.at })
            assertEquals(120, chat.summary?.covered)
            val reference = batches.last().takeLast(2).first()
            assertEquals("相邻原文", reference.source)
            assertEquals("相邻原文（仅供理解，不计入本段）\n用户：输入40\n角色：回复40", reference.text)
            val prefix = batches.last().dropLast(2)
            assertEquals(requests.last().filterNot { it.purpose == PromptPurpose.Format }.dropLast(19), prefix)
            assertEquals("此前对话摘要\n摘要1", prefix.takeLast(41).first().text)
            assertEquals("输入41", prefix.takeLast(40).first().text)
            assertEquals("回复60", prefix.last().text)
        }
        reopen(path, client) { state ->
            val chat = state.current
            val original = chat.active
            assertEquals("留到下轮", chat.draft)
            assertEquals("摘要2", chat.summary?.text)
            assertEquals(20, chat.draftPlan.input.history.size)
            chat.select(original, original.messages[89].id)
            assertNull(chat.summary)
            assertEquals(90, chat.draftPlan.input.history.size)
            chat.select(original, original.messages[109].id)
            assertEquals("摘要1", chat.summary?.text)
            assertEquals(30, chat.draftPlan.input.history.size)
            exchange(chat, "分支输入")
            assertNotSame(original, chat.active)
            assertEquals("摘要1", chat.active.summaries.single().text)
            assertTrue(chat.memory.edit(chat.active, 112, assertNotNull(chat.summary), "今晚会合"))
            assertEquals("摘要2", original.summaryAt(140)?.text)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(listOf("摘要1", "今晚会合"), chat.active.summaries.map { it.text })
            assertEquals("摘要1", chat.active.summaryAt(110)?.text)
            assertEquals("今晚会合", chat.summary?.text)
            assertEquals(140, chat.branches.first().messages.size)
        }
    }

    @Test
    fun restartPreservesTheSentPrefixAndOnlyAppendsEnabledInstructions() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.setup()
            exchange(chat, "钟楼见")
            val settings = state.library.settingsFor(chat.preset)
            val instructions = listOf(
                PromptBlock(BlockType.Text, text = "记录 {{char}} 的约定。"),
                PromptBlock(BlockType.Text, text = "不要发送", enabled = false),
                PromptBlock(BlockType.Main, text = "压缩为一句话。")
            )
            state.updatePreset(chat.preset, settings.copy(compression = CompressionPreset(blocks = instructions)))
            chat.draft = "下一轮草稿"
        }
        reopen(path, client) { state ->
            val chat = state.current
            val sent = assertNotNull(chat.lastRequest)
            chat.compress(this, 0)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            val request = batches.single()
            val prefix = sent.parts.filterNot { it.purpose == PromptPurpose.Format }
            assertEquals(prefix, request.take(prefix.size))
            assertEquals(requests.single(), sent.parts)
            assertEquals(listOf("回复1", "记录 ${chat.role.title} 的约定。", "压缩为一句话。"),
                request.drop(prefix.size).map { it.text })
            assertEquals(listOf("assistant", "user", "user"), request.takeLast(3).map { it.role })
            assertSame(sent, chat.lastRequest)
            assertEquals("下一轮草稿", chat.draft)
        }
    }

    @Test
    fun movedTurnAndCustomRolesSurviveRestartAndPartialCompression() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.setup()
            val settings = chat.preset.defaults.attach(PromptText("提示", "固定要求"), PresetModule.Chat, PromptRole.User)
                .attach(PromptText("范例", "示例回复"), PresetModule.Chat, PromptRole.Assistant)
            state.updatePreset(chat.preset, settings.move(settings.blocks.lastIndex, 0))
            exchange(chat, "前文")
            exchange(chat, "留在近期")
            assertEquals("留在近期", requests.last().first().text)
        }
        reopen(path, client) { state ->
            val chat = state.current
            assertEquals(requests.last(), chat.lastRequest!!.parts)
            chat.compress(this, 2)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            val batch = batches.single()
            assertEquals(listOf("前文", "回复1"), batch.filter { it.dialogue }.map { it.text })
            assertTrue(batch.none { it.text == "留在近期" || it.text == "回复2" })
            assertEquals("user", batch.single { it.text == "固定要求" }.role)
            assertEquals("assistant", batch.single { it.text == "示例回复" }.role)
        }
    }

    @Test
    fun snapshotKeepsOnlyWorldBookEntriesAlsoActiveWithinCoverage() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        val book = WorldBook("port", "港城", listOf(
            WorldEntry("始终", "常驻设定", constant = true),
            WorldEntry("前文", "已知地点", listOf("东岸")),
            WorldEntry("后文", "周三闭馆", listOf("档案馆"))
        ))
        state.library.worldBooks[book.id] = book
        state.library.globalBooks.add(book.id)
        exchange(chat, "东岸见")
        exchange(chat, "档案馆在哪")
        val original = assertNotNull(chat.lastRequest)
        assertTrue(original.parts.any { it.text == "周三闭馆" })
        chat.compress(this, 2)
        chat.active.backgroundCheck?.join()
        chat.active.compression?.result?.await()
        val prefix = batches.single().dropLast(1)
        assertTrue(prefix.any { it.text == "常驻设定" })
        assertTrue(prefix.any { it.text == "已知地点" })
        assertEquals(original.parts.dropLast(1).filterNot { it.text == "周三闭馆" }, prefix)
        assertEquals(original, chat.lastRequest)
    }

    @Test
    fun disablingSnapshotOnlySendsTheSelectedHistoryAndCustomInstructions() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        exchange(chat, "钟楼见")
        val settings = state.library.settingsFor(chat.preset)
        state.updatePreset(chat.preset, settings.copy(compression = CompressionPreset(false,
            listOf(PromptBlock(BlockType.Main, text = "记录时间")))))
        chat.compress(this, 1)
        chat.active.backgroundCheck?.join()
        chat.active.compression?.result?.await()
        assertEquals(listOf("用户\n钟楼见", "记录时间"), batches.single().map { it.text })
    }

    @Test
    fun changingPresetOrModelDoesNotSendTheOldSystemPrompt() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        exchange(chat, "原文")
        val model = chatModel.copy(id = "other", modelId = "another")
        state.library.configs[model.id] = model
        state.selectSummaryModel(model.id)
        chat.compress(this, 1)
        chat.active.backgroundCheck?.join()
        chat.active.compression?.result?.await()
        assertEquals("用户\n原文", batches.single().first().text)
        state.selectSummaryModel(null)
        state.selectPreset(PromptPreset.Light)
        chat.memory.compress(this, chat.active, 2, 1, null, chatModel).await()
        assertEquals("用户\n原文", batches.last().first().text)
        assertTrue(batches.flatten().none { it.role == "system" })
    }

    @Test
    fun changingEffortWhileWaitingForCompressionOnlyAffectsNextTurn() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup(6, 2)
        val settings = Thinking(manual = listOf(Effort.Low, Effort.High), chat = Effort.Low)
        state.library.configs[chatModel.id] = chatModel.copy(thinking = settings)
        gate = CompletableDeferred()
        repeat(3) { exchange(chat, "第${it + 1}轮") }
        withTimeout(3000) { started.await() }
        chat.draft = "已提交"
        chat.send(this)
        state.setChatEffort(chatModel.id, Effort.High)
        gate!!.complete(Unit)
        withTimeout(3000) { while (chat.busy) delay(1) }
        assertEquals("已提交", requests.last().last().text)
        assertEquals(Effort.Low, replyEfforts.last())
        exchange(chat, "下一轮")
        assertEquals(Effort.High, replyEfforts.last())
    }

    @Test
    fun submittedTurnWaitsOnceAndStaysOnOriginalBranch() = runBlocking {
        val chat = AppState(false, client = client).setup(6, 2)
        val east = chat.active
        val west = Branch(2, emptyList(), draft = "西岸草稿")
        chat.branches.add(west)
        gate = CompletableDeferred()
        repeat(3) { exchange(chat, "第${it + 1}轮") }
        withTimeout(3000) { started.await() }
        chat.draft = "东岸"
        chat.send(this)
        chat.select(west)
        chat.send(this)
        assertTrue(chat.checkingBudget)
        assertEquals(3, requests.size)
        gate!!.complete(Unit)
        withTimeout(3000) { while (chat.busy) delay(1) }
        assertSame(west, chat.active)
        assertEquals("西岸草稿", chat.draft)
        assertTrue(west.messages.isEmpty())
        assertNull(chat.summary)
        assertEquals(4, requests.size)
        assertEquals("东岸", east.messages[6].text)
        assertEquals(1, batches.size)
        assertEquals(listOf("此前对话摘要\n摘要1", "第3轮", "回复3", "东岸"), requests.last().takeLast(4).map { it.text })
    }

    @Test
    fun unrelatedBranchCanReplyWhileBackgroundSummaryIsPending() = runBlocking {
        val chat = AppState(false, client = client).setup(6, 2)
        val east = chat.active
        val west = Branch(2, emptyList())
        chat.branches.add(west)
        gate = CompletableDeferred()
        repeat(3) { exchange(chat, "东岸") }
        withTimeout(3000) { started.await() }
        chat.select(west)
        exchange(chat, "西岸")
        assertEquals("回复4", chat.messages.last().text)
        val snapshot = assertNotNull(chat.lastRequest)
        gate!!.complete(Unit)
        east.compression?.result?.await()
        assertNull(chat.summary)
        assertEquals(4, east.summaries.single().covered)
        assertEquals(snapshot, chat.lastRequest)
    }

    @Test
    fun oldNodeWaitsForItsOwnSummaryBeforeCreatingBranch() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        repeat(4) { exchange(chat, "原文${it + 1}") }
        val original = chat.active
        chat.select(original, original.messages[3].id)
        state.updatePreset(chat.preset, PromptSettings(historyLimit = 4).copy(keepRecent = 1))
        gate = CompletableDeferred()
        chat.draft = "新剧情"
        chat.send(this)
        withTimeout(3000) { started.await() }
        assertEquals(1, chat.branches.size)
        assertEquals("新剧情", chat.draft)
        gate!!.complete(Unit)
        withTimeout(3000) { while (chat.busy) delay(1) }
        assertEquals(2, chat.branches.size)
        assertEquals(8, original.messages.size)
        assertEquals(6, chat.messages.size)
        assertEquals(3, chat.summary?.covered)
        assertEquals(listOf("此前对话摘要\n摘要1", "回复2", "新剧情"), requests.last().takeLast(3).map { it.text })
        assertTrue(batches.single().none { "原文3" in it.text || "新剧情" in it.text })
    }

    @Test
    fun switchingToChatModelOnlyResumesRemainingBatches() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        val capacity = countInput("summary", CompressionPreset().instructions()).total + 130 + 60
        val limited = ChatModel("limited", service.id, "summary", capacity, 60)
        state.library.configs[limited.id] = limited
        state.selectSummaryModel(limited.id)
        exchange(chat, "甲".repeat(90))
        exchange(chat, "乙".repeat(90))
        val snapshot = chat.lastRequest
        chat.compress(this, 0)
        chat.active.backgroundCheck?.join()
        assertFalse(assertNotNull(chat.active.compression).result.await())
        assertNull(chat.summary)
        assertEquals("不可用", chat.active.compression?.error)
        chat.memory.retry(this, chat.active, useChat = true)
        chat.active.compression?.result?.await()
        assertEquals("已有摘要\n摘要1", batches.last().first().text)
        assertTrue(batches.last().none { '甲' in it.text })
        assertTrue(batches.last().any { '乙' in it.text })
        assertEquals(4, chat.active.summaries.single().covered)
        assertEquals(limited, chat.memory.model)
        assertEquals(snapshot, chat.lastRequest)
    }

    @Test
    fun oversizedDraftSkipsCompressionAndOversizedPromptKeepsDraftAndSnapshot() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.setup()
        exchange(chat, "首轮")
        val snapshot = assertNotNull(chat.lastRequest)
        exchange(chat, "文".repeat(7994))
        assertTrue(batches.isEmpty())
        assertEquals(7994, chat.draft.length)
        assertEquals(snapshot, chat.lastRequest)

        fun fixed(length: Int) = state.updatePreset(chat.preset, PromptSettings(listOf(
            PromptBlock(BlockType.Text, text = "设".repeat(length)), PromptBlock(BlockType.History)
        )))
        fixed(8573)
        exchange(chat, "新输入")
        assertEquals(1, batches.size)
        assertEquals(2, chat.summary?.covered)
        assertEquals(2, chat.messages.size)
        assertEquals("新输入", chat.draft)
        assertEquals(snapshot, chat.lastRequest)
        assertEquals(1, requests.size)
        assertEquals(8600, countInput("local", chat.preview.parts).total)
        assertTrue("600 Token" in chat.notice.orEmpty())
        fixed(7873)
        exchange(chat, "新输入")
        assertEquals(7900, countInput("local", requests.last()).total)
        assertEquals(2, requests.size)
        assertEquals("", chat.draft)
    }
}
