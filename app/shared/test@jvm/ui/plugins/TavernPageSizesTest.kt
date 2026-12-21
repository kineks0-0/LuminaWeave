package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.ui.chat.components.pageTransition
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.TavernPageSizes
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class TavernPageSizesTest {
    private val state = AppState(false)
    private val sizes = state.tavern.pageSizes
    private val message = ChatMessage(2, 1, false, "网页")
    private val layout = TavernPageSizes.Layout(runBlocking { readTavernFrontend() }, 64..460, 1f, 1f)

    @Test
    fun separatesChatsRepliesAndPages() {
        val reply = sizes.reply(1, 1, message, "网页", layout)
        reply.record(null, IntSize(320, 710))
        reply.record(0, IntSize(320, 260))
        reply.record(1, IntSize(320, 380))
        assertNull(sizes.reply(2, 1, message, "网页", layout).height(0, 320))
        val restored = sizes.reply(1, 1, message, "网页", layout, recognized = false)
        assertEquals(710, restored.height(null, 320))
        assertEquals(260, restored.height(0, 320))
        assertEquals(380, restored.height(1, 320))
        assertNull(restored.height(1, 480))
    }

    @Test
    fun displayTextAndLayoutChangesReplaceAllMeasurements() {
        val pending = sizes.reply(1, 1, message, "a < b", layout, recognized = false)
        assertNotSame(pending, sizes.reply(1, 1, message, "a < b", layout))
        val changes = listOf(layout.copy(limits = 120..310), layout.copy(fontScale = 1.2f),
            layout.copy(density = 2f), layout.copy(frontend = layout.frontend.copy(script = "updated")))
        for (next in changes) {
            val reply = sizes.reply(1, 1, message, "网页", layout)
            reply.record(0, IntSize(320, 380))
            assertNull(sizes.reply(1, 1, message, "网页", next).height(0, 320))
            assertNull(sizes.reply(1, 1, message, "网页", layout).height(0, 320))
        }
        assertNotSame(sizes.reply(1, 1, message, "原文", layout), sizes.reply(1, 1, message, "正则替换", layout))
    }

    @Test
    fun editingAndDeletingReleaseOldMeasurements() = runBlocking {
        val chat = state.current
        val message = ChatMessage(1, 0, false, "网页")
        chat.active.messages.add(message)
        fun reply() = sizes.reply(chat.id, chat.active.id, message, message.text, layout)
        val initial = reply()
        assertTrue(chat.editMessage(message, "已编辑"))
        val edited = reply()
        assertNotSame(initial, edited)
        assertTrue(state.deleteChat(chat))
        assertNotSame(edited, reply())
    }

    @Test
    fun loadingPreservesHeightUntilReadyAndAllowsLaterResizing() {
        val key = PageKey(sizes.reply(1, 1, message, "网页", layout), 0)
        val ready = mutableStateOf(true)
        val height = mutableStateOf(370)
        val limit = mutableStateOf(460)
        var measured = 0
        ImageComposeScene(320, 600) {
            Column {
                Spacer(Modifier.fillMaxWidth().heightIn(64.dp, limit.value.dp)
                    .onSizeChanged { measured = it.height }.pageSize(key, ready.value).height(height.value.dp))
            }
        }.use { scene ->
            var time = 0L
            fun checkHeight(expected: Int) {
                repeat(3) { scene.render(time++ * 16_666_667L).close() }
                assertEquals(expected, measured)
            }
            checkHeight(370)
            ready.value = false
            height.value = 64
            checkHeight(370)
            limit.value = 300
            checkHeight(300)
            assertEquals(370, key.reply.height(0, 320))
            height.value = 190
            ready.value = true
            checkHeight(190)
            height.value = 270
            checkHeight(270)
            assertEquals(270, key.reply.height(0, 320))
        }
    }

    @Test
    fun transitionKeepsTargetSizesAndCanReverseOrSnap() {
        val reply = PageKey(sizes.reply(1, 1, message, "网页", layout))
        val page = reply.copy(index = 0)
        val ready = mutableStateOf(false)
        val height = mutableStateOf(400)
        val width = mutableStateOf(320)
        val animate = mutableStateOf(true)
        var shown = 0
        var content = 0
        ImageComposeScene(360, 640) {
            Column {
                Column(Modifier.width(width.value.dp).pageSize(reply, ready = true)) {
                    Spacer(Modifier.fillMaxWidth().heightIn(64.dp, 460.dp)
                        .onSizeChanged { shown = it.height }.pageTransition(page, animate.value)
                        .pageSize(page, ready.value).height(height.value.dp).onSizeChanged { content = it.height })
                    Spacer(Modifier.height(20.dp))
                }
            }
        }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) { scene.render(time++ * 16_666_667L).close() }
            frames(4)
            assertEquals(200, shown)
            ready.value = true
            frames(6)
            val midway = shown
            assertTrue(midway in 201..399, "过渡高度 $midway")
            assertEquals(400, content)
            assertEquals(400, reply.reply.height(0, 320))
            assertEquals(420, reply.reply.height(null, 320))
            height.value = 120
            frames(8)
            assertTrue(shown in 121 until midway, "反向过渡高度 $shown")
            frames(16)
            assertEquals(120, shown)
            height.value = 350
            frames(5)
            animate.value = false
            frames(2)
            assertEquals(350, shown)
            assertEquals(370, reply.reply.height(null, 320))
            animate.value = true
            frames(3)
            width.value = 300
            height.value = 180
            frames(1)
            assertEquals(180, shown)
            frames(4)
            assertEquals(180, shown)
        }
    }
}
