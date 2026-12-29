package io.github.kineks0_0.luminaweave.app.summary

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.sdk.MemoryColumn
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlin.test.*

class SummaryStagesTest {
    private val service = ChatService("s", "本地", "http://localhost", "")
    private val model = ChatModel("m", service.id, "local", 16128, 512)
    private val calls = mutableListOf<List<PromptPart>>()
    private var gate: CompletableDeferred<Unit>? = null
    private var fail = -1
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            onSent()
            calls.add(parts)
            gate?.await()
            if (calls.size == fail) throw ChatFailure("中断")
            onText("记录${calls.size}")
            return null
        }
    }

    private suspend fun CoroutineScope.stages(state: AppState, store: ChatStore? = null, count: Int = 3): Conversation {
        val chat = state.harbor()
        state.chats.add(chat)
        store?.insert(listOf(chat))
        state.configureModel(LibraryItem(model.id, Kind.Model, "本地"), service, model)
        state.selectSummaryModel(model.id)
        val a = chat.branches.first()
        chat.select(a)
        for (end in 40..40 * count step 40) {
            assertTrue(chat.memory.compress(this, a, end + 20, end, chat.summary, model).await(), a.compression?.error)
        }
        assertEquals(count, calls.size)
        assertTrue(chat.memory.merge(a, 140, 2), chat.notice)
        return chat
    }

    @Test fun localRebuildReadsOnlyItsSourcesAndPublishesOnTheOriginalBranch() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store, client)
        try {
            state.restore()
            val chat = stages(state, store)
            val (a, b) = chat.branches
            val log = state.plugins.native.log(chat)
            log.append(a.messages.take(63), listOf(Change(null, "手动修正")))
            assertEquals(1, calls[1].count { "明天到东码头" in it.text })
            assertEquals(1, calls[1].count { "好，我会去" in it.text })
            assertEquals(40..79, a.summaries[1].source?.range)
            assertEquals(38..39, a.summaries[1].reference?.range)
            assertEquals(1, chat.memory.history(a, a.messages.take(90)).selected.size)
            val history = chat.memory.history()
            assertEquals(2, history.trace(62).stage?.version)
            assertEquals(4, history.trace(62).used?.version)
            assertNull(history.trace(120).stage)
            assertEquals(listOf(4, 3), history.selected.map { it.version })
            val plan = assertNotNull(history.plan(62))
            assertEquals(listOf(2, 4), plan.steps.map { it.record.version })
            assertEquals(listOf(40..79), plan.rawRanges)
            assertEquals(listOf(1, 3), plan.retained.map { it.version })
            assertEquals(4, calls.size)
            gate = CompletableDeferred()
            val job = async { chat.memory.recompress(plan) }
            withTimeout(3000) { while (calls.size < 5) yield() }
            assertEquals(1, assertIs<RecompressionStatus.Running>(a.recompression).number)
            chat.select(b)
            assertEquals(4, a.summaries.size)
            gate!!.complete(Unit)
            assertTrue(job.await(), chat.notice)
            val done = assertIs<RecompressionStatus.Done>(a.recompression)
            assertEquals(listOf(2, 4), done.previous.map { it.version })
            assertEquals(listOf(5, 6), done.updated.map { it.version })
            assertNull(b.recompression)
            assertEquals(6, calls.size)
            assertTrue(calls[4].any { "银钥匙还给" in it.text })
            assertTrue(calls[4].none { "对话 81" in it.text || "改到周日" in it.text })
            assertTrue(calls.last().any { "记录5" in it.text })
            assertTrue(calls.last().none { "记录2" in it.text || "银钥匙" in it.text })
            assertEquals(listOf(1, 5), a.summaries.last().dependencies)
            assertTrue(b.summaries.isEmpty())
            assertEquals("手动修正", log.at(a.messages).single().content)
        } finally {
            store.closeAfter(state)
        }
        reopen(path, client) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            chat.select(chat.branches.first())
            val history = chat.memory.history()
            assertEquals(listOf(6, 3), history.selected.map { it.version })
            assertEquals(5, history.trace(62).stage?.version)
            assertEquals(38..39, history.trace(62).stage?.reference?.range)
            assertEquals(2, history.trace(62).first?.version)
            assertEquals(6, history.trace(62).used?.version)
            val merge = history.selected.first()
            assertEquals(listOf(1, 5), history.inputs(merge).map { it.version })
            val original = history.previous(merge).single()
            assertEquals(listOf(1, 2), history.inputs(original).map { it.version })
            assertEquals(40..79, history.originals(history.inputs(original).last()))
            assertEquals(6, history.versions.size)
        }
    }

    @Test fun editingSharedHistoryFillsOnlyTheGapUntilOneBranchIsRecompressed() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val (a, b) = chat.branches
        b.summaries.addAll(a.summaries.take(2))
        fun context() = chat.promptPlan(input = "后来呢？").compose().parts
            .filter { it.purpose == PromptPurpose.Summary || it.purpose == PromptPurpose.History }.map { it.text }
        fun originals(range: IntRange) = range.map { chat.messages[it - 1].text }
        val (first, _, third, merge) = a.summaries
        val tail = listOf(third.part.text) + originals(121..140)
        assertEquals(2, chat.affectedMemories(a.messages[62]))
        assertTrue(chat.editMessage(a.messages[62], "在东码头归还了钥匙。"))
        assertEquals(listOf(merge.part.text) + tail, context())
        assertTrue(chat.editMessage(a.messages[62], "在东码头归还了铜钥匙。", updateMemory = true))
        assertEquals(listOf(first.part.text) + originals(41..80) + tail, context())
        val plan = assertNotNull(chat.memory.history().plan(62))
        assertEquals(listOf(40..79), plan.rawRanges)
        assertEquals(4, calls.size)
        assertTrue(chat.memory.recompress(plan))
        assertEquals(listOf(a.summaries.last().part.text) + tail, context())
        assertTrue(calls[4].any { "归还了铜钥匙" in it.text })
        chat.select(b)
        assertEquals(listOf(first.part.text) + originals(41..140), context())
        assertNull(chat.memory.history().trace(62).used)
        assertEquals(6, calls.size)
    }

    @Test fun importedBranchKeepsItsPositionSummarySourcesAndInventorySeparateFromTheOriginal() = withEmptyDatabase { path ->
        val out = ByteArrayOutputStream()
        val store = ChatStore(path)
        val state = AppState(false, store, client)
        val originalId: Int
        try {
            state.restore()
            val chat = stages(state, store)
            originalId = chat.id
            val (a, b) = chat.branches
            val log = state.plugins.native.log(chat)
            assertTrue(log.append(a.messages.take(20), listOf(
                Change(null, null, "场所/东码头", "place", mapOf("name" to "东码头")),
                Change(null, null, "我/背包", "item", mapOf("name" to "怀表", "owner" to "我", "price" to "50"),
                    listOf(MemoryColumn("price", "价值", "number", "金币")))
            )))
            assertTrue(log.append(a.messages.take(64), listOf(Change(null, null, table = "event",
                fields = mapOf("place" to "M1", "summary" to "交还银钥匙"))), evidence = MemorySource(61..63)))
            assertTrue(log.append(a.messages.take(110), listOf(Change("M2", null, "守卫", fields = mapOf("owner" to "守卫")))))
            val before = log.position(chat).entries
            assertTrue(chat.memory.recompress(assertNotNull(chat.memory.history().plan(62))))
            assertEquals(before, log.position(chat).entries)
            chat.select(b, b.messages[109].id)
            chat.draft = "留在东码头"
            val selection = mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title))
            assertTrue(state.exportData(selection, out, singleChat = true))
        } finally {
            store.closeAfter(state)
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        reopen(path, client) { assertTrue(it.importData(backup, backup.options, singleChat = true)) }
        fun AppState.imported() = chats.single { it.title == "东码头" && it.id != originalId }
        reopen(path, client) { app ->
            val copy = app.imported()
            app.open(copy)
            assertSame(copy, app.current)
            val (a, b) = copy.branches
            assertSame(b, copy.active)
            assertEquals(b.messages[109].id, copy.historyPosition)
            assertEquals("留在东码头", copy.draft)
            val host = app.plugins.native
            val log = host.log(copy)
            val watch = host.inventory(copy)!!.items.single()
            assertEquals("怀表", watch.name)
            assertContains(watch.description, "50金币")
            assertEquals(61..63, log.position(copy).eventsAt("M1").single().source?.range)
            assertNull(copy.memory.history().trace(62).used)
            copy.select(a)
            assertTrue(host.inventory(copy)!!.items.isEmpty())
            assertEquals(watch.id, log.position(copy).directory("守卫").single().fact.id)
            val trace = copy.memory.history().trace(62)
            assertEquals(2, trace.first?.version)
            assertEquals(5, trace.stage?.version)
            assertEquals(6, trace.used?.version)
            assertTrue(log.append(copy.messages, listOf(Change(watch.id, null, "我/背包", fields = mapOf("owner" to "我")))))
            assertEquals(watch, host.inventory(copy)!!.items.single())
            app.start(copy.role)
            withTimeout(5000) { while (app.currentOrNull?.status != ChatStatus.Draft) delay(5) }
            val fresh = app.current
            assertEquals(copy.role.id, fresh.role.id)
            assertTrue(fresh.memory.history().versions.isEmpty())
            assertTrue(host.log(fresh).position(fresh).entries.isEmpty())
            assertNull(host.inventory(fresh))
        }
        reopen(path, client) { app ->
            val original = app.chats.single { it.id == originalId }
            val copy = app.imported()
            assertTrue(app.loadHistory(original))
            assertTrue(app.loadHistory(copy))
            val host = app.plugins.native
            assertTrue(host.inventory(original, original.branches.first())!!.items.isEmpty())
            assertEquals("怀表", host.inventory(copy, copy.branches.first())!!.items.single().name)
            assertEquals(6, calls.size)
        }
    }

    @Test fun explicitDependenciesAndLegacyCumulativeHistoryFollowTheActualInputs() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val a = chat.active
        a.summaries[2] = a.summaries[2].copy(dependencies = listOf(2))
        val plan = assertNotNull(chat.memory.history().plan(62))
        assertEquals(listOf(2, 3, 4), plan.steps.map { it.record.version })
        assertTrue(chat.memory.recompress(plan))
        assertEquals(listOf(5), a.summaries[5].dependencies)
        assertTrue(calls[5].any { it.text == "此前对话摘要\n记录5" })
        assertTrue(calls[5].none { it.text.startsWith("已有摘要") })
        assertTrue(calls[5].any { "改到周日" in it.text })
        a.summaries.clear()
        for (version in 1..3) {
            val end = 40 * version
            a.summaries.add(MemorySummary(version, 140, end, (version - 1).takeIf { it > 0 }, "旧$version")
                .withDetails("""{"source":{"start":0,"end":${end - 1}}}"""))
        }
        val history = chat.memory.history()
        val prior = history.inputs(history.trace(62).used!!).single()
        assertEquals(history.trace(62).first, prior)
        assertEquals(40..79, history.originals(prior))
        assertEquals(0..39, history.originals(history.inputs(prior).single()))
        val legacy = assertNotNull(history.plan(62))
        assertEquals(listOf(40..79, 80..119), legacy.rawRanges)
        assertTrue(chat.memory.recompress(legacy))
        assertEquals(4, chat.summary?.baseVersion)
        assertTrue(calls[7].any { "旧1" in it.text })
        assertTrue(calls[7].none { "周五见" in it.text })
        assertTrue(calls[8].any { "记录8" in it.text })
        assertTrue(calls[8].none { "银钥匙还给" in it.text })
    }

    @Test fun laterStageUsesTheNewMergeOnlyWhenItActuallyReferencedIt() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val branch = chat.active
        val rows = branch.summaries
        rows.add(rows[2].copy(version = 5, dependencies = listOf(4)))
        val history = chat.memory.history()
        val plan = assertNotNull(history.plan(62))
        assertEquals(plan, history.plan(history.stages[1]))
        assertEquals(listOf(2, 4, 5), plan.steps.map { it.record.version })
        assertEquals(listOf(40..79, 80..119), plan.rawRanges)
        assertEquals(listOf(120..139), plan.retainedRanges)
        assertTrue(chat.memory.recompress(plan))
        assertEquals(7, calls.size)
        assertTrue(calls[4].any { "银钥匙还给" in it.text })
        assertTrue(calls[5].any { "记录5" in it.text })
        assertTrue(calls[6].any { "记录6" in it.text })
        assertTrue(calls[6].any { "改到周日" in it.text })
        assertTrue(calls.drop(4).flatten().none { "记录4" in it.text || "对话 121" in it.text })
        assertEquals(listOf(7), rows.last().dependencies)
    }

    @Test fun continuingAfterAnEditDoesNotRebuildAMergeWhoseStageWasReplaced() = runBlocking {
        val chat = stages(AppState(false, client = client), count = 2)
        val branch = chat.active
        assertTrue(chat.editMessage(branch.messages[62], "改在钟楼归还银钥匙。", updateMemory = true))
        assertTrue(chat.memory.compress(this, branch, 140, 120, chat.summary, model).await())
        val history = chat.memory.history()
        assertEquals(listOf(0..39, 40..119), history.stages.map { it.range })
        assertEquals(2, history.trace(62).first?.version)
        assertEquals(listOf(1, 2), history.inputs(branch.summaries[2]).map { it.version })
        val plan = history.planAll()
        assertEquals(listOf(0..39, 40..119), plan.rawRanges)
        assertTrue(chat.memory.recompress(plan), branch.memoryError)
        assertTrue(chat.memory.history().pending.isEmpty())
    }

    @Test fun continuingAfterAnEditDoesNotRereadTheSupersededPartOfACumulativeSummary() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val branch = chat.active
        branch.summaries.clear()
        branch.summaries.add(MemorySummary(1, 60, 40, null, "旧一"))
        branch.summaries.add(MemorySummary(2, 100, 80, 1, "旧二"))
        assertTrue(chat.editMessage(branch.messages[62], "改在钟楼归还银钥匙。", updateMemory = true))
        assertTrue(chat.memory.compress(this, branch, 140, 70, chat.summary, model).await())
        val plan = chat.memory.history().planAll()
        assertEquals(listOf(0..39, 40..69), plan.rawRanges)
        assertEquals(listOf(70..139), plan.retainedRanges)
        assertTrue(chat.memory.recompress(plan), branch.memoryError)
        assertEquals(70, chat.memory.history().covered)
    }

    @Test fun allCompressedContentUsesOnlyFreshSummariesAndKeepsTheTail() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val plan = chat.memory.history().planAll()
        assertEquals(listOf(0..39, 40..79, 80..119), plan.rawRanges)
        assertEquals(listOf(120..139), plan.retainedRanges)
        assertTrue(plan.retained.isEmpty())
        assertTrue(chat.memory.recompress(plan))
        assertEquals(8, calls.size)
        assertTrue(calls.drop(4).flatten().none { part ->
            "对话 121" in part.text || (1..4).any { "记录$it" in part.text }
        })
        assertEquals(listOf(5, 6), chat.active.summaries.last().dependencies)
        assertEquals(listOf(8, 7), chat.memory.history().selected.map { it.version })
    }

    @Test fun aNewSummaryBeforeConfirmationOrAChangedSourceDuringGenerationStopsPublication() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val branch = chat.active
        val original = chat.memory.history()
        val plan = assertNotNull(original.plan(62))
        assertTrue(chat.memory.edit(branch, 140, original.stages[1], "手动补充的约定"))
        assertFalse(chat.memory.recompress(plan))
        assertEquals(4, calls.size)
        val before = branch.summaries.toList()
        val revised = assertNotNull(chat.memory.history().plan(62))
        gate = CompletableDeferred()
        val job = async { chat.memory.recompress(revised) }
        withTimeout(3000) { while (calls.size < 5) yield() }
        branch.messages[62] = branch.messages[62].copy(hiddenExtension(0))
        gate!!.complete(Unit)
        assertFalse(job.await())
        assertEquals(5, calls.size)
        assertIs<RecompressionStatus.Failed>(branch.recompression)
        assertEquals(before, branch.summaries.toList())
    }

    @Test fun editingTheOriginalAfterPreviewRequiresConfirmationAgain() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val branch = chat.active
        val plan = assertNotNull(chat.memory.history().plan(62))
        val before = branch.summaries.toList()
        assertTrue(chat.editMessage(branch.messages[62], "银钥匙放在了钟楼。"))
        assertFalse(chat.memory.recompress(plan))
        assertEquals(4, calls.size)
        assertEquals(before, branch.summaries.toList())
        assertTrue(chat.memory.recompress(assertNotNull(chat.memory.history().plan(62))))
        assertTrue(calls[4].any { "银钥匙放在了钟楼" in it.text })
    }

    @Test fun selectingAnInactiveCumulativeSummaryRebuildsItsMissingBaseFirst() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val branch = chat.active
        branch.summaries.clear()
        for (i in 1..3) branch.summaries.add(MemorySummary(i, 140, i * 40, (i - 1).takeIf { it > 0 }, "旧$i"))
        assertTrue(chat.editMessage(branch.messages[62], "交还钥匙", updateMemory = true))
        val history = chat.memory.history()
        val plan = history.plan(setOf(3))
        assertEquals(listOf(40..79, 80..119), plan.rawRanges)
        assertEquals(listOf(1), plan.retained.map { it.version })
        assertTrue(chat.memory.recompress(plan))
        assertTrue(calls[4].any { "旧1" in it.text })
        assertTrue(calls[5].any { "记录5" in it.text })
        assertTrue(calls.drop(4).flatten().none { "旧2" in it.text || "旧3" in it.text })
    }

    @Test fun traceUsesTheReadingPositionAndDistinguishesSkippedAndUnknownSources() {
        val chat = AppState(false).harbor()
        val a = chat.active
        a.messages[61] = a.messages[61].copy(hiddenExtension(0))
        val stage = MemorySummary(1, 100, 80, null, "还钥匙", source = chat.messageContext().source(40..79),
            kind = SummaryKind.Stage)
        a.summaries.add(stage)
        chat.select(a, 99)
        assertNull(chat.memory.history().trace(62).first)
        chat.select(a, 100)
        val history = chat.memory.history()
        assertEquals(stage, history.trace(62).first)
        assertEquals(stage, history.trace(62).used)
        assertTrue(history.trace(61).skipped)
        assertNull(history.trace(61).first)
        assertNull(history.trace(61).used)
        assertNull(history.trace(80).first)
        a.summaries[0] = stage.copy(stale = true)
        assertEquals(1, chat.memory.history().trace(62).first?.version)
        assertNull(chat.memory.history().trace(62).used)
        a.summaries[0] = MemorySummary(2, 100, 80, 1, "旧摘要")
        assertNull(chat.memory.history().originals(a.summaries.single()))
        assertNull(chat.memory.history().trace(62).first)
        assertNull(chat.memory.history().plan(62))
        assertFalse(chat.memory.history().planAll().complete)
    }

    @Test fun failedSaveLeavesNoPartialVersionsAfterRestart() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store, client)
        try {
            state.restore()
            stages(state, store)
        } finally {
            store.closeAfter(state)
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_merge BEFORE INSERT ON chat_summary WHEN NEW.version=6
                BEGIN SELECT RAISE(ABORT, 'reject merge'); END""")
        }
        reopen(path, client) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            chat.select(chat.branches.first())
            val before = chat.active.summaries.toList()
            assertFalse(chat.memory.recompress(assertNotNull(chat.memory.history().plan(62))))
            assertIs<RecompressionStatus.Failed>(chat.active.recompression)
            assertEquals(6, calls.size)
            assertEquals(before, chat.active.summaries.toList())
        }
        reopen(path, client) { app ->
            val chat = app.chats.single { it.title == "东码头" }
            assertTrue(app.loadHistory(chat))
            assertEquals(4, chat.branches.first().summaries.size)
        }
    }

    @Test fun failedOrCancelledRebuildKeepsThePreviousVersion() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val plan = assertNotNull(chat.memory.history().plan(62))
        val original = chat.active.summaries.toList()
        fail = 6
        assertFalse(chat.memory.recompress(plan))
        assertEquals("中断", chat.active.memoryError)
        assertEquals(original, chat.active.summaries.toList())
        gate = CompletableDeferred()
        val task = launch { chat.memory.recompress(plan) }
        withTimeout(3000) { while (calls.size < 7) yield() }
        task.cancelAndJoin()
        assertEquals(original, chat.active.summaries.toList())
        assertNull(chat.active.organizing)
        assertIs<RecompressionStatus.Cancelled>(chat.active.recompression)
        assertNull(chat.active.memoryError)
    }

    @Test fun filteringReplacesOnlyUnsafeSectionsUntilTheNextNormalCompression() = runBlocking {
        val state = AppState(false, client = client)
        val chat = stages(state)
        val rule = RegexScript(find = "<状态>.*?</状态>", promptOnly = true)
        state.library.globalScripts = listOf(rule.copy(promptOnly = false, markdownOnly = true))
        assertEquals(listOf(4, 3), chat.memory.history().selected.map { it.version })
        state.library.globalScripts = listOf(rule.copy(replace = "中间规则"))
        assertEquals(listOf(1, 3), chat.memory.history().selected.map { it.version })
        state.library.globalScripts = listOf(rule)
        val prefix = chat.memory.history().prefix()
        assertTrue(prefix.first().text.endsWith("记录1"))
        assertTrue(prefix.last().text.endsWith("记录3"))
        assertEquals(42, prefix.size)
        val request = chat.promptPlan(input = "后来呢？").compose().parts
        assertTrue(request.any { "银钥匙还给" in it.text && "openui-lang" in it.text })
        assertTrue(request.none { "仅展示" in it.text || "记录4" in it.text })
        assertEquals(4, calls.size)
        assertTrue(chat.memory.compress(this, chat.active, 140, 130, chat.summary, model).await())
        assertTrue(chat.memory.history().pending.isEmpty())
        assertEquals(listOf(6, 3, 7), chat.memory.history().selected.map { it.version })
        assertTrue(calls.drop(4).flatten().none { "中间规则" in it.text || "仅展示" in it.text })
        assertEquals(1, calls.drop(4).flatten().count { "银钥匙还给" in it.text })
    }


    @Test fun onlyTheSummaryBudgetTriggersAMergeAndTheStageSourcesRemainAvailable() = runBlocking {
        val state = AppState(false, client = client)
        val chat = state.harbor()
        val a = chat.active
        state.configureModel(LibraryItem(model.id, Kind.Model, "本地"), service, model)
        val limited = model.copy(maxOutput = 12)
        assertTrue(chat.memory.compress(this, a, 60, 40, null, limited).await())
        assertEquals(1, calls.size)
        assertTrue(chat.memory.compress(this, a, 100, 80, chat.summary, limited).await())
        assertEquals(3, calls.size)
        assertEquals(listOf(1, 2), chat.summary?.dependencies)
        assertEquals(listOf(1, 2), chat.memory.history().stages.map { it.version })
        assertEquals(SummaryKind.Merge, chat.summary?.kind)
        assertTrue(calls.last().none { "银钥匙" in it.text })
        assertEquals(2, chat.memory.history().trace(62).stage?.version)
    }

    @Test fun sourceEditsAffectItsNeighbourButRewritingOnlyAnEarlierSummaryDoesNot() = runBlocking {
        val chat = stages(AppState(false, client = client))
        val a = chat.active
        val history = chat.memory.history()
        assertEquals(listOf(1, 4), history.plan(39)?.steps?.map { it.record.version })
        assertEquals(listOf(1, 2, 4), a.summaries.affectedBy(39))
        assertTrue(chat.memory.edit(a, 140, history.stages.first(), "手动修正的邀请"))
        assertTrue(chat.memory.history().selected.first().manual)
        val plan = assertNotNull(chat.memory.history().plan(39))
        assertEquals(listOf(5, 4), plan.steps.map { it.record.version })
        assertTrue(chat.memory.recompress(plan), chat.notice)
        assertEquals(listOf(6, 2), a.summaries.last().dependencies)
        assertEquals(3, chat.summary?.version)
        assertTrue(chat.editMessage(a.messages[39], "改去钟楼好吗？"))
        val edited = chat.memory.history()
        assertEquals(listOf(6, 7), edited.plan(edited.stages.first())?.steps?.map { it.record.version })
        val neighbour = assertNotNull(edited.plan(39))
        assertEquals(listOf(2, 6, 7), neighbour.steps.map { it.record.version })
        assertTrue(chat.memory.recompress(neighbour))
        assertEquals(2, calls.takeLast(3).flatten().count { "改去钟楼好吗" in it.text })
        assertEquals(2, chat.memory.history().plan(39)?.steps?.size)
    }

    @Test fun overviewIsReaderOnlyAndKeepsItsCutoffAndSources() = runBlocking {
        val state = AppState(false, client = client)
        val chat = stages(state)
        val a = chat.active
        val old = chat.promptPlan(input = "后来呢？").compose().parts
        val log = state.plugins.native.log(chat)
        log.append(a.messages.take(20), listOf(Change(null, "我来取钥匙")))
        assertNull(chat.memory.history().overview)
        assertEquals(4, calls.size)
        assertTrue(chat.memory.generateOverview(a, 140))
        val overview = assertNotNull(chat.memory.history().overview)
        assertEquals(140, overview.covered)
        assertEquals(listOf(4, 3), overview.dependencies)
        assertEquals(120, chat.summary?.covered)
        assertEquals(old, chat.promptPlan(input = "后来呢？").compose().parts)
        assertEquals("我来取钥匙", log.at(chat.messages).single().content)
        assertNull(chat.memory.history(a, a.messages.take(139)).overview)
        fail = 6
        assertFalse(chat.memory.generateOverview(a, 140))
        assertEquals(overview, chat.memory.history().overview)
        assertTrue(chat.memory.recompress(assertNotNull(chat.memory.history().plan(62))))
        assertNull(chat.memory.history().overview)
    }
}
