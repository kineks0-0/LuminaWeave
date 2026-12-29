package io.github.kineks0_0.luminaweave.app.chat

import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.AppContent
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay
import io.github.kineks0_0.luminaweave.ui.chatSettled
import io.github.kineks0_0.luminaweave.ui.components.TabPages
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageBody
import io.github.kineks0_0.luminaweave.domain.chat.MessagePage
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.data.local.conversation.preloadTavernHistory
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernMessageOwner
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlin.test.*
import kotlin.time.TimeSource

class PagingTest {
    @Test
    fun interruptedChatEntryDoesNotStartWebViewsOnExit() {
        val target = mutableStateOf(Tab.Sessions)
        var starts = 0
        ImageComposeScene(360, 780) {
            val tabs = updateTransition(target.value)
            val settled = tabs.chatSettled
            tabs.TabPages(Modifier) { tab ->
                if (tab == Tab.Chat && settled) LaunchedEffect(Unit) { starts++ }
            }
        }.use { scene ->
            var frame = 0L
            fun frames(count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            frames(4)
            target.value = Tab.Chat
            frames(5)
            target.value = Tab.Sessions
            frames(3)
            assertEquals(0, starts)
            target.value = Tab.Chat
            frames(5)
            assertEquals(0, starts)
            frames(20)
            assertEquals(1, starts)
        }
    }

    @Test
    fun chatShowsMessagesDuringEntryEvenAfterQuickTabSwitches() {
        val state = AppState(false)
        state.current.active.messages.add(ChatMessage(1, 0, false, "会话正文"))
        state.tab = Tab.Sessions
        ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun hasMessage() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .any { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "会话正文" } == true }
            frames(4)
            state.tab = Tab.Chat
            frames(5)
            assertTrue(hasMessage())
            state.tab = Tab.Sessions
            frames(2)
            state.tab = Tab.Chat
            frames(20)
            assertTrue(hasMessage())
        }
    }

    @Test
    fun jumpingToAnOlderMessageKeepsItsPositionWhenPrepending() {
        val chat = AppState(false).current
        chat.active.messages.addAll((1..150).map { ChatMessage(it, it - 1, true, "消息-$it") })
        ImageComposeScene(360, 640) {
            Transcript(chat, {}, {}, {}, {}, initialMessageId = 80)
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(12) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun visible() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            settle()
            assertTrue("消息-80" in visible(), visible().toString())
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(180f, 320f), scrollDelta = Offset(0f, -5f))
            settle()
            assertTrue(visible().any { it.startsWith("消息-7") }, visible().toString())
        }
    }

    @Test
    fun openingShowsRecentTextAndDraftBeforeStoryIsReady() = runBlocking {
        val state = AppState(false)
        state.tab = Tab.Sessions
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val page = object : MessagePage {
            override var loaded = false
            override suspend fun preload() {
                started.complete(Unit)
                resume.await()
                loaded = true
            }
            override fun body(id: Int): MessageBody {
                check(loaded)
                return MessageBody("{{setvar::地点::山顶}}", emptyMap())
            }
            override fun release() { loaded = false }
        }
        val branch = Branch(1, listOf(
            ChatMessage(1, 0, false, null, false, 0, page, null, null, false),
            ChatMessage(2, 1, true, "最新消息")
        ), draft = "未发送的草稿")
        val chat = state.createChat(state.current.role, "", "", listOf(branch))
        state.chats.add(chat)
        val opening = async { state.open(chat) }
        try {
            withTimeout(5000) { started.await() }
            assertSame(chat, state.current)
            assertEquals(Tab.Chat, state.tab)
            ImageComposeScene(360, 780) { AppContent(state, false) {} }.use { scene ->
                repeat(12) { scene.render(it * 16_666_667L).close() }
                val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == chat.draft })
                assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> line.text == "最新消息" } == true })
                assertFalse(chat.storyReady)
                resume.complete(Unit)
                opening.await()
                assertTrue(chat.storyReady)
                assertEquals("山顶", chat.storyVariables["地点"])
            }
        } finally {
            resume.complete(Unit)
        }
    }

    @Test
    fun transcriptAndTavernShareColdHistoryAndReloadAfterRelease() = runBlocking {
        val state = AppState(false)
        val chat = state.current
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val page = object : MessagePage {
            var loads = 0
            override var loaded = false
            override suspend fun preload() {
                loads++
                started.complete(Unit)
                resume.await()
                loaded = true
            }
            override fun body(id: Int): MessageBody {
                check(loaded)
                return MessageBody("楼层$id", emptyMap())
            }
            override fun release() { loaded = false }
        }
        chat.active.messages.addAll((1..2).map { ChatMessage(it, it - 1, true, null, false, 0, page, null, null, false) })
        val session = TavernSession(state, chat)
        val display = MessageDisplay(chat)
        withTimeout(5000) {
            val view = async { display.prepareStory() }
            started.await()
            val script = async(start = CoroutineStart.UNDISPATCHED) { session.prepareInput() }
            try {
                assertFalse(chat.storyReady)
                assertFalse(view.isCompleted)
                assertFalse(script.isCompleted)
            } finally {
                resume.complete(Unit)
            }
            view.await()
            script.await()
            assertTrue(chat.storyReady)
            assertEquals(1, page.loads)
            assertEquals("楼层2", chat.story?.text(chat.messages.last()))
            val replay = requireNotNull(chat.storyReplay)
            chat.releasePages()
            chat.publishReplay(replay)
            assertFalse(chat.storyReady)
            session.prepareHistory()
            assertTrue(page.loaded)
            assertEquals(2, page.loads)
            chat.releasePages()
            chat.select(chat.active, 1)
            session.prepareHistory()
            assertFalse(page.loaded)
            display.prepareStory()
            assertTrue(page.loaded)
            assertEquals(3, page.loads)
            assertEquals(listOf(1), chat.storyPath.map { it.id })
        }
    }

    @Test
    fun loadingReleasedHistoryDoesNotReenterStoryCalculation() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("INSERT INTO chat VALUES(100,'Lan','历史','',100,1,0,'Saved')")
            db.execSQL("INSERT INTO branch(chat,id,tip,draft,waiting,visited,opening,position) VALUES(100,1,1,'',0,1,-1,0)")
            db.execSQL("INSERT INTO message(chat,id,parent,fromUser,body,interrupted) VALUES(100,1,0,0,'回复',0)")
        }
        reopen(path) { state ->
            val chat = state.current
            val message = chat.messages.single()
            chat.releasePages()
            assertFalse(message.page!!.loaded)
            val story = derivedStateOf { message.text }
            val event = async { story.value }
            assertEquals("回复", story.value)
            assertEquals("回复", event.await())
        }
    }

    @Test
    fun singleBranchKeepsAbsolutePositionsAndFollowsOutOfOrderParents() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("INSERT OR REPLACE INTO preference VALUES('tavernEnabled',0)")
            db.execSQL("INSERT INTO chat VALUES(100,'Lan','顺序','',100,1,0,'Saved'),(101,'Lan','导入','',99,1,0,'Saved')")
            db.execSQL("INSERT INTO branch(chat,id,tip,draft,waiting,visited,opening,position) VALUES(100,1,125,'',0,1,-1,0),(101,1,3,'',0,1,-1,0)")
            db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<125)
                INSERT INTO message(chat,id,parent,fromUser,body,interrupted)
                SELECT 100,n,n-1,n%2,'消息'||n,0 FROM seq""")
            db.execSQL("""INSERT INTO message(chat,id,parent,fromUser,body,interrupted)
                VALUES(101,2,0,1,'甲',0),(101,1,2,0,'乙',0),(101,3,1,1,'丙',0)""")
        }
        reopen(path) { state ->
            val path = state.current.messages
            assertEquals((1..125).toList(), path.map { it.id })
            assertEquals((76..125).toList(), path.filter { it.page?.loaded == true }.map { it.id })
            path[74].page!!.preload()
            assertEquals("消息75", path[74].text)
            assertEquals(100, path.count { it.page?.loaded == true })
            state.open(state.chats.single { it.id == 101 })
            assertEquals(listOf("甲", "乙", "丙"), state.current.messages.map { it.text })
        }
    }

    @Test
    fun pagesReadOnlyTheirBodiesAndKeepBranchPositions() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("INSERT OR REPLACE INTO preference VALUES('tavernEnabled',0)")
            db.execSQL("INSERT INTO chat VALUES(100,'Lan','长会话','',100,1,0,'Saved')")
            db.execSQL("INSERT INTO branch(chat,id,tip,draft,waiting,visited,opening,position) VALUES(100,1,10000,'草稿',0,1,-1,0),(100,2,10001,'',0,2,-1,0)")
            db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<10000)
                INSERT INTO message(chat,id,parent,fromUser,body,interrupted)
                SELECT 100,n,n-1,n%2,n||printf('%01024d',0),0 FROM seq""")
            db.execSQL("INSERT INTO message(chat,id,parent,fromUser,body,interrupted) VALUES(100,10001,9900,0,'分支',0)")
            db.execSQL("""INSERT INTO message_extension VALUES
                (100,1,'$TavernMessageOwner',0,'{"is_hidden":true}'),
                (100,2,'$TavernMessageOwner',1,'{"is_hidden":true}')""")
            db.execSQL("INSERT INTO message_extension VALUES(100,9900,'test',0,'旧扩展')")
        }
        val start = TimeSource.Monotonic.markNow()
        reopen(path) { state ->
            val chat = state.current
            val messages = chat.messages
            assertEquals(10000, messages.size)
            assertEquals(50, messages.count { it.page?.loaded == true })
            assertFalse(chat.branches.last().messages.last().page!!.loaded)
            val plan = chat.promptPlan(input = "下一句")
            assertSame(messages[1], plan.input.scan.path.first())
            assertEquals(messages.takeLast(plan.input.settings.historyLimit), plan.input.history)
            assertTrue(plan.input.history.size > 50)
            val before = TimeSource.Monotonic.markNow()
            messages[9949].page!!.preload()
            println("10k restore ${before - start}, previous page ${before.elapsedNow()}")
            assertEquals(100, messages.count { it.page?.loaded == true })
            val prompt = plan.compose().parts
            assertEquals("旧扩展", messages[9899].extension("test"))
            assertEquals(prompt, chat.promptPlan(input = "下一句").compose().parts)
            preloadTavernHistory(chat.storyPath)
            assertTrue(messages.all { it.page?.loaded == true })
            assertFalse(chat.branches.last().messages.last().page!!.loaded)
            assertTrue(messages.first().text.startsWith("1"))
            assertSame(messages[9899], chat.branches.last().messages[9899])
            chat.select(chat.branches.last(), 9900)
            state.open(state.chats.last())
            assertNull(chat.sessionPreview)
            assertTrue(messages.none { it.page?.loaded == true })
            state.open(chat)
            assertEquals(9900, chat.messages.size)
            assertTrue(chat.messages.last().text.startsWith("9900"))
            assertEquals("草稿", chat.branches.first().draft)
        }
    }

    @Test
    fun searchesPastFirstPageAndOrdersTies() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            for (i in 100..200) {
                db.execSQL("INSERT INTO chat VALUES($i,'Lan','会话$i','',900,1,0,'Saved')")
                db.execSQL("INSERT INTO branch(chat,id,tip,draft,waiting,visited,opening,position) VALUES($i,1,0,'',0,1,-1,0)")
                db.execSQL("INSERT INTO library VALUES('book$i','Book','书$i')")
            }
        }
        reopen(path) { state ->
            val page = state.sessionPage("", "Lan", 30)!!.first()
            assertEquals((200 downTo 171).toList(), page.map { it.id })
            assertEquals(100, state.sessionPage("会话100", null, 30)!!.first().single().id)
            assertTrue(state.sessionPage("会话100", "Nan", 30)!!.first().isEmpty())
            assertEquals("book200", state.shelfPage(Kind.Book, "书200", null, 30)!!.first().single().id)
            val chat = state.chats.single { it.id == 100 }
            state.open(chat)
            assertEquals(100, state.sessionPage("", null, 30)!!.first().first().id)
        }
    }
}
