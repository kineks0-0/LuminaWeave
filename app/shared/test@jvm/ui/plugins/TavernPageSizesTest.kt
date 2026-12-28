package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.ui.components.blockTransition
import io.github.kineks0_0.luminaweave.ui.chat.components.PageSlot
import io.github.kineks0_0.luminaweave.ui.chat.components.replyTransition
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
    fun latestPageRetentionCountsFromTheEndAndRespectsDisabledCaching() {
        val reply = sizes.reply(1, 1, message, "网页", layout)
        val first = PageKey(reply, index = 0, pageCount = 3)
        assertFalse(first.keepLatest(message.id, null))
        assertFalse(first.keepLatest(message.id + 1, 0))
        assertTrue(first.keepLatest(message.id, 0))
        assertFalse(first.keepLatest(message.id, 2))
        assertTrue(first.copy(index = 1).keepLatest(message.id, 2))
    }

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
    fun pendingRecognitionKeepsOtherScriptedMeasurements() {
        val scripted = layout.copy(scriptPanel = "script")
        val first = sizes.reply(1, 1, message, "网页", scripted)
        first.record(0, IntSize(320, 345))
        sizes.reply(1, 1, message.copy(id = 3), "另一条", layout, recognized = false)
        assertSame(first, sizes.reply(1, 1, message, "网页", scripted))
        assertEquals(345, first.height(0, 320))
    }

    @Test
    fun replacementUsesOldMeasurementsOnlyWhileLoadingAtTheSameWidth() {
        val first = sizes.reply(1, 1, message, "原文", layout)
        first.record(0, IntSize(320, 345))
        assertTrue(sizes.isCurrent(first))
        val changed = sizes.reply(1, 1, message, "替换后", layout)
        assertFalse(sizes.isCurrent(first))
        assertTrue(sizes.isCurrent(changed))
        assertEquals(345, changed.placeholder(0, 320))
        assertFalse(changed.measured(0))
        assertNull(changed.placeholder(0, 360))
        assertNull(changed.placeholder(1, 320))
        changed.record(0, IntSize(320, 220))
        assertEquals(220, changed.placeholder(0, 320))
        assertNull(sizes.reply(1, 2, message, "替换后", layout).placeholder(0, 320))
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
    fun streamedPagesMeasureAtFullHeightBehindOneLineUntilReady() {
        sizes.reply(1, 1, message, "网页", layout)
        val key = PageKey(sizes.reply(1, 1, message, "网页", layout, fromStream = true), 0)
        assertTrue(key.reply.fromStream)
        assertSame(key.reply, sizes.reply(1, 1, message, "网页", layout))
        val ready = mutableStateOf(false)
        var shown = 0
        var measured = 0
        val target = mutableStateOf(180)
        ImageComposeScene(320, 600) {
            Column {
                PageSlot(key, !ready.value, true, Modifier.fillMaxWidth().onSizeChanged { shown = it.height }) {
                    Spacer(Modifier.fillMaxWidth().heightIn(64.dp, 460.dp)
                        .onSizeChanged { measured = it.height }.pageSize(key, ready.value).height(target.value.dp))
                }
            }
        }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) { scene.render(time++ * 16_666_667L).close() }
            frames(4)
            val line = shown
            assertTrue(line in 1..63)
            assertEquals(180, measured)
            target.value = 380
            frames(8)
            assertEquals(line, shown)
            assertEquals(380, measured)
            assertNull(key.reply.height(0, 320))
            ready.value = true
            frames(1)
            assertEquals(line, shown)
            frames(4)
            assertTrue(shown in line + 1 until 380)
            assertEquals(380, measured)
            assertEquals(380, key.reply.height(0, 320))
            frames(20)
            assertEquals(380, shown)
        }
    }

    @Test
    fun replyTransitionStartsAtLastStreamHeightWithoutResizingContent() {
        var shown = 0
        var content = 0
        val preparing = mutableStateOf(true)
        val body = mutableStateOf(24.dp)
        ImageComposeScene(320, 600) {
            Column {
                Box(Modifier.fillMaxWidth().onSizeChanged { shown = it.height }) {
                    if (preparing.value) Spacer(Modifier.height(160.dp))
                    Spacer(replyTransition(160, preparing.value).height(body.value).onSizeChanged { content = it.height })
                }
            }
        }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) { scene.render(time++ * 16_666_667L).close() }
            frames(24)
            assertEquals(160, shown)
            assertEquals(24, content)
            body.value = 360.dp
            frames(4)
            assertEquals(160, shown)
            assertEquals(360, content)
            preparing.value = false
            frames(1)
            assertEquals(160, shown)
            assertEquals(360, content)
            frames(5)
            assertTrue(shown in 161..359)
            frames(24)
            assertEquals(360, shown)
        }
    }

    @Test
    fun replacedBlocksAnimateIndependentlyAcrossRecognitionResults() {
        val first = PageKey(sizes.reply(1, 1, message, "原文", layout))
        val second = PageKey(sizes.reply(1, 1, message, "替换后", layout))
        val current = mutableStateOf(first)
        var text = 0
        var page = 0
        ImageComposeScene(320, 640) {
            val key = current.value
            Column(Modifier.fillMaxWidth().pageSize(key, ready = true)) {
                Spacer(Modifier.onSizeChanged { text = it.height }.blockTransition(key.reply.transitions)
                    .height(if (key == first) 60.dp else 240.dp))
                PageSlot(key.copy(index = 0), false, true, Modifier.onSizeChanged { page = it.height }) {
                    Spacer(Modifier.fillMaxWidth().height(if (key == first) 300.dp else 180.dp))
                }
            }
        }.use { scene ->
            var frame = 0L
            fun frames(count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            frames(4)
            current.value = second
            frames(6)
            assertTrue(text in 61..239)
            assertTrue(page in 181..299)
            assertEquals(420, second.reply.height(null, 320))
            current.value = first
            frames(6)
            assertEquals(360, first.reply.height(null, 320))
            assertEquals(0, second.reply.transitions.target(0))
            frames(20)
            assertEquals(60, text)
            assertEquals(300, page)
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
                        .onSizeChanged { shown = it.height }.blockTransition(page.reply.transitions, animate.value)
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
