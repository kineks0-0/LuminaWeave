package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.coroutines.*
import kotlin.test.*

class PluginConversationTest {
    private val plugin = PluginPackage(
        """{"id":"example.timeline","sdk":1,"name":"时间线","version":"1","entry":"main.js",
            "sessionEvents":["manual"],"declarations":[{"name":"message.edited","purpose":"订阅"},
            {"name":"message.read","purpose":"读取"},{"name":"extension.write","purpose":"保存"}]}""",
        """host.onSession(s => s.pendingEdits().forEach(e => s.requestUpdate(e.messageId)))
           host.onMessageEdited(async e => e.saveExtension({ title: e.contentRevision + " · " + await e.readText() }))""",
        enabled = true
    )

    private suspend fun until(complete: () -> Boolean) = withTimeout(5000) {
        while (!complete()) delay(10)
    }

    @Test
    fun timelineFollowsTheVisiblePathAndRestoresOnlyStaleEditedNodes() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            val other = state.chats.first { it.title == "花店的雨天" }
            assertTrue(state.loadHistory(other))
            val runtime = TimelinePlugin(plugin)
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                runtime.listen(state.events) { id -> chat.takeIf { id == it.id } }
            }
            try {
                val shared = chat.messages.first()
                assertTrue(other.editMessage(other.messages.first(), "其他会话"))
                assertTrue(chat.editMessage(shared, "共同历史"))
                until { chat.messages.first().extension(plugin.owner) == "1 · 共同历史" }
                assertEquals(1, runtime.edits)
                assertNull(other.messages.first().extension(plugin.owner))
                assertTrue(chat.editMessage(chat.messages.last(), "第一条路"))
                chat.select(chat.branches.last())
                until { chat.branches.first().messages.last().extension(plugin.owner) != null }
                assertEquals(listOf("1 · 共同历史"), chat.messages.mapNotNull { it.extension(plugin.owner) })
                assertTrue(chat.editMessage(chat.messages.last(), "另一条路"))
                until { chat.messages.last().extension(plugin.owner) == "1 · 另一条路" }
                chat.select(chat.active, shared.id)
                assertEquals(listOf("1 · 共同历史"), chat.messages.mapNotNull { it.extension(plugin.owner) })
                chat.returnToOrigin()
                assertEquals(3, runtime.edits)
            } finally {
                listener.cancelAndJoin()
            }
            assertTrue(chat.editMessage(chat.messages.first(), "中间版本"))
            assertTrue(chat.editMessage(chat.messages.first(), "最终版本"))
            assertNull(chat.messages.first().extension(plugin.owner))
            chat.draft = "草稿"
        }
        reopen(path) { state ->
            val chat = state.current
            val runtime = TimelinePlugin(plugin)
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                runtime.listen(state.events) { id -> chat.takeIf { it.id == id } }
            }
            try {
                runtime.session(chat.id, "manual")
                until { chat.messages.first().extension(plugin.owner) == "3 · 最终版本" }
                runtime.session(chat.id, "manual")
                until { runtime.activeChat == null }
                assertEquals(0, runtime.edits)
                assertEquals(listOf("3 · 最终版本", "1 · 另一条路"), chat.messages.mapNotNull { it.extension(plugin.owner) })
                assertEquals("草稿", chat.draft)
                chat.select(chat.branches.first())
                assertEquals(listOf("3 · 最终版本", "1 · 第一条路"), chat.messages.mapNotNull { it.extension(plugin.owner) })
                assertNull(chat.lastRequest)
            } finally {
                listener.cancelAndJoin()
            }
        }
    }

    @Test
    fun oldListenerCannotUnsubscribeItsReplacement() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            val old = TimelinePlugin(plugin)
            val current = TimelinePlugin(plugin)
            val first = launch(start = CoroutineStart.UNDISPATCHED) { old.listen(state.events) { chat } }
            val second = launch(start = CoroutineStart.UNDISPATCHED) { current.listen(state.events) { chat } }
            first.cancelAndJoin()
            try {
                assertTrue(chat.editMessage(chat.messages.first(), "换版"))
                until { chat.messages.first().extension(plugin.owner) == "1 · 换版" }
                assertEquals(0, old.edits)
                assertEquals(1, current.edits)
            } finally {
                second.cancelAndJoin()
            }
        }
    }

    @Test
    fun simultaneousExtensionsDoNotBlockEachOtherOrOverwriteNewText() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            val node = chat.messages.first()
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                chat.saveExtension(node.id, "one", MessageExtension(0, "甲"))
            }
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                chat.saveExtension(node.id, "two", MessageExtension(0, "乙"))
            }
            assertFalse(chat.busy)
            assertTrue(first.await())
            assertTrue(second.await())
            for (branch in chat.branches) {
                assertEquals("甲", branch.messages.first().extension("one"))
                assertEquals("乙", branch.messages.first().extension("two"))
            }
            val pending = launch(start = CoroutineStart.UNDISPATCHED) {
                chat.saveExtension(node.id, "three", MessageExtension(0, "丙"))
            }
            assertTrue(chat.editMessage(node, "新的正文"))
            pending.join()
            assertEquals("新的正文", chat.messages.first().text)
            assertNull(chat.messages.first().extension("three"))
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            val node = chat.messages.first()
            assertEquals("新的正文", node.text)
            assertEquals("甲", node.extensions["one"]?.payload)
            assertEquals("乙", node.extensions["two"]?.payload)
            assertNull(node.extension("three"))
        }
    }
}
