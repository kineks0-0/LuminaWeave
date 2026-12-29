package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.mikepenz.markdown.model.State as MarkdownState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.DisplayOffsets
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.chat.components.message.*
import io.github.kineks0_0.luminaweave.ui.render.MessageBlockSize
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.render.messageBlocks
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap

class MessageDisplayTest {
    private class Reply(text: String) {
        private val chat = AppState(false).current
        val display = MessageDisplay(chat)
        var message by mutableStateOf(ChatMessage(2, 1, false, text))
        var streaming by mutableStateOf(true)
        var playback by mutableStateOf(ReplyPlayback())

        fun scene(smooth: Boolean = false) = ImageComposeScene(380, 360) {
            CompositionLocalProvider(
                LocalSmoothStreaming provides smooth,
                LocalStreamingAnimation provides StreamingAnimation.Blur
            ) {
                Column {
                    MessageItem(chat, message, 0, streaming, rememberLazyListState(),
                        { _, _ -> }, {}, {}, {}, null, display, playback)
                }
            }
        }
    }

    @Test
    fun finishingKeepsTheLastGlyphOnItsOriginalRevealCurve() {
        // 把光标留在取样区外，只比较末字。
        val text = "灯            "
        fun frames(finish: Boolean): List<List<Float>> {
            val reply = Reply(text)
            return reply.scene().use { scene ->
                val samples = List(38) { frame ->
                    if (finish && frame == 6) reply.streaming = false
                    scene.render(frame * 16_666_667L).use {
                        val pixels = it.toComposeImageBitmap().toPixelMap()
                        List(36 * 48) { i -> pixels[i % 36, i / 36].alpha }
                    }
                }
                val labels = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                assertEquals(listOf(if (finish) text else text + "●"), labels)
                samples
            }
        }
        val reference = frames(false)
        val completed = frames(true)
        assertTrue(reference.distinct().size > 10)
        for (frame in 6..30) assertTrue(reference[frame] == completed[frame], "第 $frame 帧的末字提前变清晰")
    }

    @Test
    fun cachedFinalTableWaitsForTheLastPacketAndItsCells() = runBlocking {
        val first = "| 地点 | 时刻 |\n| --- | --- |\n| 门廊 | 傍晚 |"
        val reply = Reply(first)
        val last = reply.message.copy(text = first + "\n| 旧书店 | 入夜 |")
        val entry = reply.display.entry(last, 0)
        val final = entry.present(entry.request(false, false), "回复")
        reply.scene(smooth = true).use { scene ->
            var frame = 0L
            suspend fun advance() {
                scene.render(frame++ * 16_666_667L).close()
                delay(2)
            }
            withTimeout(3000) { while (reply.playback.visible < first.length) advance() }
            repeat(36) { advance() }
            // 最后一行和生成结束同帧到达，定稿命中缓存时也要先播完这一行。
            reply.message = last
            reply.streaming = false
            advance()
            assertEquals(first.length, reply.playback.visible)
            assertTrue(reply.playback.hasPendingText(last.text))
            withTimeout(3000) { while (reply.playback.visible < last.text.length) advance() }
            repeat(8) { advance() }
            assertFalse(reply.playback.hasPendingText(last.text))
            assertTrue(reply.playback.hasPendingReveal(last.text))
            assertNotNull(reply.playback.current?.offsets)
            repeat(30) { advance() }
            assertEquals(final, reply.playback.current)
        }
    }

    @Test
    fun restartingDuringTheLastRevealUsesTheNewPlayback() {
        val reply = Reply("窗外的灯亮了。")
        reply.scene(smooth = true).use { scene ->
            var frame = 0L
            fun advance() = scene.render(frame++ * 16_666_667L).close()
            repeat(8) { advance() }
            reply.streaming = false
            advance()
            reply.playback = ReplyPlayback()
            reply.streaming = true
            repeat(24) { advance() }
            assertEquals(reply.message.text.length, reply.playback.visible)
        }
    }

    @Test
    fun delayedPreparationAllowsPlaybackAndScrollingAndCannotOverwriteANewerSnapshot() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val calls = AtomicInteger()
        val slow = object : AbstractList<RegexScript>() {
            override val size = 1
            override fun get(index: Int): RegexScript {
                calls.incrementAndGet()
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                done.countDown()
                return RegexScript(find = "第二版", replace = "迟到的正文")
            }
        }
        val first = "沿岸的路灯依次亮起。".repeat(4)
        val input = mutableStateOf(DisplayInput(first, emptyList(), Target.Reply, "", null))
        val playback = ReplyPlayback()
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ImageComposeScene(360, 480) {
            scroll = rememberScrollState()
            val content = rememberStreamContent(input.value.text, input.value)
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                Column(Modifier.verticalScroll(scroll)) {
                    StreamingReplyText(content, playback, 1, Modifier, null, null) {}
                    Spacer(Modifier.height(900.dp))
                }
            }
        }.use { scene ->
            var frame = 0L
            fun advance() = scene.render(frame++ * 16_666_667L).close()
            repeat(4) { advance() }
            val before = playback.progress.intValue
            try {
                input.value = input.value.copy(text = "第二版", rules = slow)
                advance()
                assertTrue(entered.await(1, TimeUnit.SECONDS))
                scroll.scrollTo(48)
                repeat(20) { advance() }
                assertEquals(48, scroll.value)
                assertTrue(playback.progress.intValue > before)
                assertEquals(first, playback.current?.text)
                input.value = input.value.copy(text = "第三版", rules = emptyList())
                advance()
                assertEquals("第三版", playback.current?.text)
            } finally {
                release.countDown()
            }
            assertTrue(done.await(1, TimeUnit.SECONDS))
            repeat(20) { advance(); delay(1) }
            assertEquals(1, calls.get())
            assertEquals("第三版", playback.current?.text)
        }
    }

    @Test
    fun animationFramesReuseTheParsedDocument() = runBlocking {
        val source = "**书店**\n\n| 地点 | 时刻 |\n| --- | --- |\n| 门廊 | 傍晚 |\n| 书架 | 入夜 |"
        val playback = ReplyPlayback()
        ImageComposeScene(340, 460) {
            val content = rememberStreamContent(source)
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                StreamingReplyText(content, playback, 1, Modifier, null, null) {}
            }
        }.use { scene ->
            var frame = 0L
            fun advance() = scene.render(frame++ * 16_666_667L).close()
            while (playback.current?.text != source && frame < 100) {
                advance()
                delay(2)
            }
            val document = assertNotNull(playback.current?.parts?.first()?.document)
            val positions = mutableSetOf<Int>()
            repeat(90) {
                advance()
                assertSame(document, playback.current?.parts?.first()?.document)
                positions.add(playback.visible)
            }
            assertTrue(positions.size > 2, positions.toString())
            assertEquals(source.length, playback.visible)
        }
    }

    @Test
    fun playbackUsesTheDisplayedVersionAndKeepsPendingTextHidden() {
        val previous = MessageDisplay.Prepared("她走进书店。")
        val next = MessageDisplay.Prepared("她走进旧书店。门铃响了。")
        val playback = ReplyPlayback()
        playback.display(previous, previous.text.length, null, null)
        playback.change(MessageDisplay.Prepared("她走进茶馆。"))
        val change = playback.change(next)
        assertEquals(ReplyChange(3, 3, 7), change)
        playback.display(next, 7, change, null)
        assertNull(playback.change(MessageDisplay.Prepared("她走进旧书店。有人来了。")))
        assertEquals(ReplyChange(3, 4, 6), playback.change(previous))
        assertEquals(ReplyChange(0, 7, 0), playback.change(MessageDisplay.Prepared("")))
    }

    @Test
    fun rewriteKeepsTheNewCaptureInTheUnplayedSuffix() {
        val rule = RegexScript(find = "书店。(门铃)", replace = "旧书店。$1")
        val parser = StreamParser()
        fun render(text: String) = parser.prepare(text, DisplayInput(text, listOf(rule), Target.Reply, "", null))
        val previous = render("她走进书店。")
        val next = render("她走进书店。门铃响了。")
        val change = assertNotNull(next.changeFrom(previous, previous.text.length))
        assertEquals("她走进旧书店。", next.text.take(change.visible))
        assertEquals("门铃响了。", next.text.drop(change.visible))
    }

    @Test
    fun regexAndFoldedPagesMapTheStartOfNewText() {
        val chat = AppState(false).current
        chat.library.globalScripts = listOf(
            RegexScript(find = "门前", replace = "<div>门前</div>"),
            RegexScript(find = "书店(?=铃)", replace = "图书馆"),
            RegexScript(find = "图书馆", replace = "老图书馆")
        )
        fun render(raw: String): MessageDisplay.Prepared {
            val input = chat.displayInput(ChatMessage(2, 1, false, raw), 0)
            val offsets = DisplayOffsets(raw)
            return MessageDisplay.Prepared(input.stream(true, offsets), offsets = offsets)
        }
        val previous = render("门前书店")
        val next = render("门前书店铃声响起")
        assertEquals("${HtmlSlot}老图书馆铃声响起", next.text)
        val change = assertNotNull(next.changeFrom(previous, previous.text.length))
        assertEquals("${HtmlSlot}老图书馆", next.text.take(change.visible))
        assertEquals("铃声响起", next.text.drop(change.visible))
    }

    @Test
    fun preparesPanelProfileWithWebContentOffCallerThread() = runBlocking<Unit> {
        val caller = Thread.currentThread()
        val display = MessageDisplay(AppState(false).current, scriptProfile = {
            assertNotSame(caller, Thread.currentThread())
            "脚本版本"
        })
        val message = ChatMessage(1, 0, false, "<div>湖边</div>")
        val result = display.entry(message, 0).prepare(message.text, readTavernFrontend(), "测试")
        assertEquals("脚本版本", result.panelProfile)
        assertNotNull(result.pages.single().sourceSignature)
    }

    @Test
    fun onlyUnresolvedMirroredRepliesWaitForScripts() {
        val chat = AppState(false).current
        val reply = ChatMessage(2, 1, false, "正文")
        var loading = true
        val display = MessageDisplay(chat, loading = { loading }) { true }
        assertTrue(display.waitingForMirror(reply))
        assertFalse(display.waitingForMirror(reply.copy(fromUser = true)))
        assertFalse(display.waitingForMirror(reply.copy(interrupted = true)))
        loading = false
        assertFalse(display.waitingForMirror(reply))
        loading = true
        display.replace(reply.variableKey, null, null)
        assertFalse(display.waitingForMirror(reply))
    }

    @Test
    fun onlyShortPlainTextCanBeShownBeforeBackgroundPreparation() {
        val display = MessageDisplay(AppState(false).current)
        val entry = display.entry(ChatMessage(1, 0, false, "原始正文"), 0)
        val request = entry.request(hideTags = false, web = false)
        fun withText(text: String) = request.copy(input = request.input.copy(text = text))

        assertEquals("原始正文", request.plainSnapshot()?.text)
        assertNull(withText("文".repeat(MessageBlockSize + 1)).plainSnapshot())
        assertNull(withText("**正文**").plainSnapshot())
        assertNull(withText("<image>插图</image>").copy(hideTags = true).plainSnapshot())
        assertNull(request.copy(replacement = "替换正文").plainSnapshot())
        assertNull(request.copy(pipeline = display.pipeline.value).plainSnapshot())
        val rule = RegexScript(find = "原始", replace = "最新")
        assertNull(request.copy(input = request.input.copy(rules = listOf(rule))).plainSnapshot())
    }

    @Test
    fun displayTracksTextRulesAndDepth() = runBlocking {
        val chat = AppState(false).current
        val display = MessageDisplay(chat)
        val message = ChatMessage(1, 0, false, "原始正文")
        val entry = display.entry(message, 0)
        assertEquals(message.text, entry.text())
        val request = entry.request(hideTags = false, web = false)
        val prepared = entry.present(request, "测试")
        assertSame(prepared, display.entry(message, 0).ready(request))
        chat.library.globalScripts = listOf(RegexScript(name = "替换", find = "原始", replace = "最新",
            targets = listOf(Target.Reply.code), markdownOnly = true, maxDepth = 0))
        assertNull(entry.ready(entry.request(hideTags = false, web = false)))
        assertEquals("最新正文", entry.text())
        assertEquals(message.text, display.entry(message, 1).text())
        assertEquals("编辑", display.entry(message.copy(text = "编辑"), 1).text())
    }

    @Test
    fun finalHistoryAndEditUseMatchingDocumentsAndPreserveTheRawMessage() = runBlocking {
        val chat = AppState(false).current
        chat.library.globalScripts = listOf(
            RegexScript(find = "原始", replace = "**角色**", markdownOnly = true),
            RegexScript(find = "原始", replace = "**用户**", targets = listOf(Target.User.code), markdownOnly = true)
        )
        val display = MessageDisplay(chat)
        val raw = "原始\n\n| 地点 |\n| --- |\n| 书店 |\n\n```openui-lang\nroot = Col([])\n```"
        val message = ChatMessage(2, 1, false, raw)
        suspend fun render(owner: MessageDisplay, value: ChatMessage): MessageDisplay.Prepared {
            val entry = owner.entry(value, 0)
            val request = entry.request(hideTags = false, web = true)
            return entry.present(request, "测试")
        }
        val final = render(display, message)
        val document = assertNotNull(final.parts.single().document)
        assertTrue(final.text.startsWith("**角色**"))
        assertEquals(final.text, assertIs<MarkdownState.Success>(document.state).content)
        assertEquals(final.text.indexOf("```"), document.fences.values.single().offset)
        assertTrue(document.fences.values.single().closed)
        val reopened = render(MessageDisplay(chat, display.cache), message)
        assertSame(document, reopened.parts.single().document)
        val sameEdit = message.copy(text = raw, contentRevision = 1)
        val editing = display.entry(sameEdit, 0)
        assertNull(editing.ready(editing.request(hideTags = false, web = true)))
        assertSame(document, render(display, sameEdit).parts.single().document)
        val changed = sameEdit.copy(text = raw.replace("书店", "茶馆"), contentRevision = 2)
        val updated = render(display, changed)
        assertNotSame(document, updated.parts.single().document)
        assertTrue("茶馆" in updated.text && "书店" !in updated.text)
        assertTrue(render(display, ChatMessage(1, 0, true, raw)).text.startsWith("**用户**"))
        assertEquals(raw, message.text)
    }

    @Test
    fun streamingDefersWebTemplatesAndKeepsTextRules() = runBlocking {
        val state = AppState(false)
        state.plugins.loadFrontend()
        val chat = state.current
        val page = "<div><details>状态</details></div><script>show()</script>"
        chat.library.globalScripts = listOf(
            RegexScript(find = "原始", replace = "最新"),
            RegexScript(find = "(正文)@状态@", replace = "$1$page"),
            RegexScript(find = "@尾页@", replace = "```html\n<html>尾页</html>\n```"),
            RegexScript(find = "最新", replace = "更新")
        )
        val message = ChatMessage(1, 0, false, "原始正文@状态@\n中间\n@尾页@")
        val display = MessageDisplay(chat)
        val streaming = display.entry(message, 0, streaming = true)
        assertEquals("更新正文$HtmlSlot\n中间\n$HtmlSlot", streaming.visibleText())
        assertEquals(0, display.cache.regex.misses)
        val final = display.entry(message, 0)
        assertEquals(chat.displayText(message, 0), final.visibleText())
        val prepared = final.prepare(final.visibleText(), chat.tavernFrontend, "测试")
        assertEquals(listOf(page, "<html>尾页</html>"), prepared.pages.map { it.html })
        assertEquals(listOf("更新正文", "中间", ""), prepared.parts.map { it.text })
        val misses = display.cache.pages.misses
        assertSame(prepared, final.preload(assertNotNull(chat.tavernFrontend), "测试", prepared))
        assertEquals(misses, display.cache.pages.misses)
        state.plugins.enableTavern(false)
        assertEquals(final.visibleText(), streaming.visibleText())
    }

    @Test
    fun streamingShowsOneLinePerHtmlPageWithoutExposingTheSource() = runBlocking {
        val state = AppState(false)
        state.plugins.loadFrontend()
        val display = MessageDisplay(state.current)
        val message = ChatMessage(1, 0, false, "开头<div>源码</div>中间```html\n<html>未完")
        val stream = display.entry(message, 0, streaming = true)
        val visible = stream.visibleText()
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalSmoothStreaming provides false) {
                StreamingReplyText(visible, message.id)
            }
        }.use { scene ->
            scene.render(0).close()
            val labels = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            assertEquals(listOf("开头", "</> HTML", "中间", "</> HTML"), labels)
        }
        assertEquals(message.text, display.entry(message, 0).visibleText())
    }

    @Test
    fun nonWebTagsAreRecognizedOnlyOnce() = runBlocking {
        val frontend = readTavernFrontend()
        val display = MessageDisplay(AppState(false).current)
        val message = ChatMessage(1, 0, false, "<think>不是网页</think>" + "正文".repeat(3000))
        val entry = display.entry(message, 0)
        val result = entry.pages(frontend, message.text, "测试")
        assertTrue(result.isEmpty())
        assertSame(result, display.entry(message, 0).cached(frontend, message.text))
        assertNull(entry.cached(frontend, "其他内容"))
        assertNull(entry.cached(frontend.copy(script = frontend.script + "\n"), message.text))
    }

    @Test
    fun returningToStreamingTextRetainsProgress() {
        val visible = mutableStateOf(true)
        val progress = mutableIntStateOf(0)
        val text = "尚在生成的回复。".repeat(50)
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                if (visible.value) StreamingReplyText(text, 1, progress = progress)
            }
        }.use { scene ->
            var time = 0L
            fun render() = scene.render(time++ * 16_666_667L).close()
            repeat(5) { render() }
            val before = progress.intValue
            assertTrue(before in 1 until text.length)
            visible.value = false
            render()
            visible.value = true
            render()
            val shown = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            assertTrue(shown.any { it.text.startsWith(text.take(before)) })
        }
    }

    @Test
    fun returningToARewrittenStreamContinuesFromTheLastVisibleSnapshot() = runBlocking {
        val chat = AppState(false).current
        chat.library.globalScripts = listOf(RegexScript(find = "书店。(?=门铃)", replace = "旧书店。", markdownOnly = true))
        val display = MessageDisplay(chat)
        val playback = ReplyPlayback()
        val original = ChatMessage(2, 1, false, "她走进书店。")
        val message = mutableStateOf<ChatMessage?>(original)
        ImageComposeScene(380, 300) {
            message.value?.let {
                val entry = display.entry(it, 0, streaming = true)
                val content = entry.contentState(false, false, "回复", null, playback)
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    StreamingReplyText(requireNotNull(content.preview), playback, it.id, Modifier, null, null) {}
                }
            }
        }.use { scene ->
            var frame = 0L
            suspend fun advance() {
                scene.render(frame++ * 16_666_667L).close()
                delay(2)
            }
            withTimeout(3000) { while (playback.visible < original.text.length) advance() }
            assertEquals(original.text.length, playback.visible)
            message.value = null
            advance()
            message.value = original.copy(text = original.text + "门铃响了。")
            val expected = "她走进旧书店。门铃响了。"
            val positions = mutableListOf<Int>()
            withTimeout(3000) {
                while (playback.visible < expected.length) {
                    advance()
                    positions.add(playback.visible)
                }
            }
            assertEquals(6, positions.first())
            assertTrue(positions.zipWithNext().all { (a, b) -> b in a..a + 1 }, positions.toString())
            assertEquals(expected, playback.current?.text)
            assertEquals(expected.length, positions.last())
        }
    }

    @Test
    fun returningToCompletedReplyPreservesPosition() = runBlocking {
        val chat = AppState(false).current
        repeat(25) { chat.active.messages.add(ChatMessage(it + 1, it, true, "历史消息 $it")) }
        val body = (1..240).joinToString("\n") { "第 $it 行，沿岸路灯渐次亮起。" }
        val blocks = messageBlocks(body)
        assertTrue(blocks.size > 1)
        assertEquals(body, blocks.joinToString("\n"))
        chat.active.messages.add(ChatMessage(26, 25, false, body))
        ImageComposeScene(360, 640) { Transcript(chat, {}, {}, {}, {}) }.use { scene ->
            var time = 0L
            suspend fun settle() = repeat(14) { scene.render(time++ * 16_666_667L).close(); delay(2) }
            suspend fun wheel(delta: Float) {
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(180f, 320f), scrollDelta = Offset(0f, delta))
                settle()
            }
            fun firstBlock() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == blocks.first() }
            // 阅读末尾时首段已离屏，需确认确实回到了上一条消息。
            fun inHistory() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .any { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.startsWith("历史消息 ") == true }
            settle()
            for (i in 1..30) {
                wheel(-50f)
                if (inHistory() && firstBlock() == null) break
            }
            assertTrue(inHistory())
            assertNull(firstBlock())
            for (i in 1..20) {
                wheel(12f)
                if (firstBlock() != null) break
            }
            val start = assertNotNull(firstBlock()).positionInRoot.y
            assertTrue(start > -640f)
            wheel(40f)
            val reading = assertNotNull(firstBlock()).positionInRoot.y
            settle()
            assertEquals(reading, assertNotNull(firstBlock()).positionInRoot.y, 1f)
            scene.render(time * 16_666_667L).use { image ->
                Bitmap().use { region ->
                    region.allocN32Pixels(240, 180)
                    assertTrue(image.readPixels(region, 30, 320))
                    val pixels = assertNotNull(region.readPixels())
                    assertTrue((4 until pixels.size step 4).any { pixels[it + 3] != pixels[3] })
                }
            }
        }
    }
}
