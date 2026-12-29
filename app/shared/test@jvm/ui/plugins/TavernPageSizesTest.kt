package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.ui.components.messageViewport
import io.github.kineks0_0.luminaweave.ui.components.prepareMarkdown
import io.github.kineks0_0.luminaweave.ui.chat.components.TavernMessage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.ui.components.MessageViewport
import io.github.kineks0_0.luminaweave.ui.theme.LocalStyles
import io.github.kineks0_0.luminaweave.ui.theme.StyleColors
import io.github.kineks0_0.luminaweave.ui.theme.replyBubble
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.display.Bubble
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageDisplay
import io.github.kineks0_0.luminaweave.ui.chat.components.ReplyPlayback
import io.github.kineks0_0.luminaweave.ui.chat.components.ReplyTransition
import io.github.kineks0_0.luminaweave.ui.chat.components.PageSlot
import io.github.kineks0_0.luminaweave.ui.chat.components.FollowBottomEffect
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalStreamingFollow
import io.github.kineks0_0.luminaweave.ui.chat.components.behindPreview
import io.github.kineks0_0.luminaweave.ui.chat.components.rememberReplyTransition
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.app.plugins.render.TavernPageSizes
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class TavernPageSizesTest {
    @androidx.compose.runtime.Composable
    private fun ReplyTransition.display(text: String) {
        val playback = remember { ReplyPlayback() }
        val content = remember(text) { MessageDisplay.Prepared(text) }
        SideEffect { playback.finish(content, this) }
    }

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
                PageSlot(!ready.value, Modifier.fillMaxWidth().onSizeChanged { shown = it.height }.messageViewport()) {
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
            frames(44)
            assertEquals(380, shown)
        }
    }

    @Test
    fun unavailablePageOnlyReplacesItsSlotAndKeepsSurroundingTextMounted() = runBlocking {
        val html = "<div>内页</div>"
        val source = "**前文**\n$html\n**后文**"
        val start = source.indexOf(html)
        val reply = message.copy(text = source)
        val page = TavernPage(start until start + html.length, html)
        val content = MessageDisplay.Prepared(source, listOf(page)).withDocuments { prepareMarkdown(it, null) }
        val key = PageKey(sizes.reply(1, 1, reply, source, layout, fromStream = true))
        val web = TavernWebSettings(64..460, true)
        ImageComposeScene(360, 680) {
            CompositionLocalProvider(LocalTavernWeb provides web) {
                TavernMessage(content, reply, "内页", key, Modifier.fillMaxWidth()) { false }
            }
        }.use { scene ->
            // JVM 的 WebPanel 直接调用加载失败时的后备内容。
            val frames = List(10) { frame ->
                scene.render(frame * 16_666_667L).close()
                scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).mapNotNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.let { it.text to node.id }
                }.toMap()
            }
            assertTrue("</> HTML" in frames.first())
            assertTrue("网页加载失败" in frames.last())
            assertFalse("</> HTML" in frames.last())
            for (label in listOf("前文", "后文")) {
                val first = frames.first().getValue(label)
                assertTrue(frames.all { it[label] == first })
            }
        }
    }

    @Test
    fun bottomStaysAlignedDuringReplyAndPageHeightChanges() {
        for (mode in StreamingFollow.entries) {
            val follow = mutableStateOf(true)
            val receiving = mutableStateOf(true)
            val body = mutableStateOf(48)
            val web = mutableStateOf(100)
            lateinit var scroll: LazyListState
            ImageComposeScene(320, 420) {
                scroll = rememberLazyListState(2)
                CompositionLocalProvider(LocalStreamingFollow provides mode) {
                    FollowBottomEffect(scroll, 2, receiving.value, { follow.value }) {
                        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = 24.dp)) {
                            item { Spacer(Modifier.height(600.dp)) }
                            item {
                                val transition = requireNotNull(rememberReplyTransition(1))
                                val text = body.value.toString()
                                transition.display(text)
                                Box(Modifier.messageViewport().then(transition.modifier())) {
                                    Column {
                                        Spacer(Modifier.height(body.value.dp))
                                        PageSlot(false, Modifier.fillMaxWidth()) {
                                            Spacer(Modifier.fillMaxWidth().height(web.value.dp))
                                        }
                                    }
                                }
                            }
                            item { Spacer(Modifier) }
                        }
                    }
                }
            }.use { scene ->
                var frame = 0L
                fun render() = scene.render(frame++ * 16_666_667L).close()
                fun tail() = scroll.layoutInfo.visibleItemsInfo.single { it.index == 1 }
                fun verify(count: Int) = List(count) {
                    render()
                    val row = tail()
                    assertEquals(396, row.offset + row.size, "$mode frame $frame")
                    row.size
                }
                repeat(4) { render() }
                body.value = 120
                val growing = verify(8)
                body.value = 170
                val continued = verify(44)
                assertTrue(growing.distinct().size > 3)
                assertTrue(continued.first() - growing.last() in 0..20)
                assertEquals(270, continued.last())
                receiving.value = false
                web.value = 380
                assertTrue(verify(7).distinct().size > 2)
                web.value = 150
                assertEquals(320, verify(44).last())
                follow.value = false
                web.value = 360
                repeat(18) { render() }
                assertTrue(scroll.canScrollForward)
            }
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
                val transition = requireNotNull(rememberReplyTransition(1))
                val pending = preparing.value
                val text = if (pending) "旧内容" else "正文"
                transition.display(text)
                Box(Modifier.fillMaxWidth().onSizeChanged { shown = it.height }.messageViewport().then(transition.modifier())) {
                    if (pending) Spacer(Modifier.fillMaxWidth().height(160.dp).background(Color.Red))
                    val modifier = if (pending) behindPreview() else Modifier
                    Spacer(modifier.fillMaxWidth().height(body.value).background(Color.Blue).onSizeChanged { content = it.height })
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
            fun color() = scene.render(time++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap()[12, 12] }
            val mixed = color()
            assertTrue(mixed.red > 0f && mixed.blue > 0f)
            body.value = 420.dp
            frames(1)
            assertEquals(420, content)
            assertTrue(shown in 161..359)
            frames(16)
            assertEquals(0f, color().red)
            frames(7)
            assertEquals(Color.Blue, color())
            assertTrue(shown < 420)
            frames(20)
            assertEquals(420, shown)
            preparing.value = true
            frames(6)
            assertTrue(shown > 240)
            val fading = scene.render(time * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap()[12, 240] }
            assertTrue(fading.blue > 0f && fading.alpha in 0.5f..0.99f, "原文应在外层可见范围内淡出 $fading")
        }
    }

    @Test
    fun bubbleKeepsItsOpacityAndRoundedBottomDuringGrowthAndShrink() {
        val styles = StyleColors(AppearanceSettings(reply = Bubble(true, 100, radius = 18, opacity = 60)), true)
        val height = mutableStateOf(50)
        var shown = 0
        ImageComposeScene(200, 360) {
            CompositionLocalProvider(LocalStyles provides styles) {
                val viewport = remember { MessageViewport() }
                val transition = requireNotNull(rememberReplyTransition(1))
                val value = if (height.value == 50) "短" else "长"
                transition.display(value)
                Column(Modifier.onSizeChanged { shown = it.height }.messageViewport(viewport = viewport)) {
                    Spacer(Modifier.height(28.dp))
                    Box(transition.modifier()) {
                        Spacer(Modifier.replyBubble(viewport).width(100.dp).height(height.value.dp))
                    }
                }
            }
        }.use { scene ->
            var time = 0L
            fun pixels() = scene.render(time++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap() }
            repeat(3) { pixels() }
            val initial = shown
            val color = pixels()[45, 48]
            assertEquals(.6f, color.alpha, .01f)
            for (target in listOf(190, 50)) {
                height.value = target
                repeat(40) {
                    val frame = pixels()
                    assertEquals(0f, frame[45, 18].alpha)
                    assertEquals(color, frame[45, 48])
                    assertEquals(color, frame[45, shown - 3])
                    assertEquals(0f, frame[1, shown - 2].alpha)
                    assertEquals(0f, frame[150, 48].alpha)
                }
                assertEquals(initial + target - 50, shown)
            }
        }
    }

    @Test
    fun rewriteOnlyBlursTheChangedLineAndPlainAppendDoesNotReplayIt() {
        val text = mutableStateOf("FIRST LINE\nMIDDLE AAA\nLAST LINE")
        var lineStart = 0
        var lineEnd = 0
        ImageComposeScene(320, 160) {
            val transition = requireNotNull(rememberReplyTransition(1))
            val value = text.value
            val region = transition.region(0)
            transition.display(value)
            Box(Modifier.fillMaxWidth().then(transition.modifier())) {
                BasicText(value, region.modifier, onTextLayout = {
                    region.layout = it
                    lineStart = it.getLineTop(1).toInt()
                    lineEnd = it.getLineBottom(1).toInt()
                })
            }
        }.use { scene ->
            var frame = 0L
            fun pixels() = scene.render(frame++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap() }
            val before = pixels()
            text.value = "FIRST LINE\nMIDDLE BBB\nLAST LINE"
            repeat(7) { pixels() }
            val mixed = pixels()
            repeat(25) { pixels() }
            val after = pixels()
            assertTrue(lineStart > 0 && lineEnd > lineStart)
            assertTrue((0..120).any { x -> (lineStart until lineEnd).any { y ->
                before[x, y].alpha == 0f && after[x, y].alpha == 0f && mixed[x, y].alpha > 0f
            } })
            text.value += "\nAPPEND"
            repeat(6) { pixels() }
            val appended = pixels()
            for (x in 0..120) for (y in 0 until lineEnd + lineStart) {
                if (x < 45 || y !in lineStart until lineEnd) assertEquals(before[x, y], mixed[x, y], "unchanged pixel $x,$y")
                assertEquals(after[x, y], appended[x, y], "append pixel $x,$y")
            }
        }
    }

    @Test
    fun replacementBlursBothEdgesAndFinishesWithSharpTextBounds() {
        val replaced = mutableStateOf(false)
        ImageComposeScene(160, 80) {
            val transition = requireNotNull(rememberReplyTransition(1))
            val next = replaced.value
            val text = if (next) "新" else "旧"
            transition.display(text)
            Box(Modifier.fillMaxSize().then(transition.modifier())) {
                Spacer(Modifier.offset(x = if (next) 96.dp else 16.dp).size(48.dp)
                    .background(if (next) Color.Blue else Color.Red))
            }
        }.use { scene ->
            var frame = 0L
            fun pixels() = scene.render(frame++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap() }
            assertEquals(0f, pixels()[65, 24].alpha)
            replaced.value = true
            repeat(7) { pixels() }
            val mixed = pixels()
            assertTrue(mixed[65, 24].alpha > 0f && mixed[94, 24].alpha > 0f)
            repeat(12) { pixels() }
            val focusing = pixels()
            assertEquals(0f, focusing[32, 24].alpha)
            assertTrue(focusing[94, 24].alpha > 0f)
            repeat(10) { pixels() }
            val focused = pixels()
            assertEquals(0f, focused[94, 24].alpha)
            assertEquals(Color.Blue, focused[96, 24])
        }
    }

    @Test
    fun replacedBlocksUseFinalSizesWhileOnlyTheMessageAnimates() {
        val first = PageKey(sizes.reply(1, 1, message, "原文", layout))
        val second = PageKey(sizes.reply(1, 1, message, "替换后", layout))
        val current = mutableStateOf(first)
        var text = 0
        var page = 0
        var shown = 0
        ImageComposeScene(320, 640) {
            val key = current.value
            Column(Modifier.fillMaxWidth().onSizeChanged { shown = it.height }.messageViewport().pageSize(key, ready = true)) {
                Spacer(Modifier.onSizeChanged { text = it.height }
                    .height(if (key == first) 60.dp else 240.dp))
                PageSlot(false, Modifier.onSizeChanged { page = it.height }) {
                    Spacer(Modifier.fillMaxWidth().height(if (key == first) 300.dp else 180.dp))
                }
            }
        }.use { scene ->
            var frame = 0L
            fun frames(count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            frames(4)
            current.value = second
            frames(6)
            assertEquals(240, text)
            assertEquals(180, page)
            assertTrue(shown in 361..419)
            assertEquals(420, second.reply.height(null, 320))
            current.value = first
            frames(6)
            assertEquals(360, first.reply.height(null, 320))
            assertEquals(420, second.reply.height(null, 320))
            frames(44)
            assertEquals(360, shown)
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
                Column(Modifier.width(width.value.dp).onSizeChanged { shown = it.height }
                    .messageViewport(animate.value).pageSize(reply, ready = true)) {
                    Spacer(Modifier.fillMaxWidth().heightIn(64.dp, 460.dp)
                        .pageSize(page, ready.value).height(height.value.dp).onSizeChanged { content = it.height })
                    Spacer(Modifier.height(20.dp))
                }
            }
        }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) { scene.render(time++ * 16_666_667L).close() }
            frames(4)
            assertEquals(220, shown)
            ready.value = true
            frames(6)
            val midway = shown
            assertTrue(midway in 221..419, "过渡高度 $midway")
            assertEquals(400, content)
            assertEquals(400, reply.reply.height(0, 320))
            assertEquals(420, reply.reply.height(null, 320))
            height.value = 120
            frames(1)
            assertEquals(120, content)
            val turningPoint = shown
            repeat(7) {
                val before = shown
                frames(1)
                assertTrue(shown in 141..before)
            }
            assertTrue(shown < turningPoint)
            frames(44)
            assertEquals(140, shown)
            height.value = 350
            frames(5)
            animate.value = false
            frames(2)
            assertEquals(370, shown)
            assertEquals(370, reply.reply.height(null, 320))
            animate.value = true
            frames(3)
            width.value = 300
            height.value = 180
            frames(1)
            assertEquals(200, shown)
            frames(4)
            assertEquals(200, shown)
        }
    }
}
