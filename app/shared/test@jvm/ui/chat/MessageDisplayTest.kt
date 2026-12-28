package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.variableKey
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.ui.chat.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import kotlin.test.*

class MessageDisplayTest {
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
    fun displayTracksTextRulesAndDepth() = runBlocking {
        val chat = AppState(false).current
        val display = MessageDisplay(chat)
        val message = ChatMessage(1, 0, false, "原始正文")
        val entry = display.entry(message, 0)
        assertEquals(message.text, entry.text())
        val request = entry.request(hideTags = false, web = false)
        val prepared = entry.present(request, "测试", replacing = false, behindPreview = false)
        assertSame(prepared, display.entry(message, 0).ready(request))
        chat.library.globalScripts = listOf(RegexScript(name = "替换", find = "原始", replace = "最新",
            targets = listOf(Target.Reply.code), markdownOnly = true, maxDepth = 0))
        assertNull(entry.ready(entry.request(hideTags = false, web = false)))
        assertEquals("最新正文", entry.text())
        assertEquals(message.text, display.entry(message, 1).text())
        assertEquals("编辑", display.entry(message.copy(text = "编辑"), 1).text())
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
        assertEquals(listOf("更新正文", "中间", ""), prepared.parts)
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
