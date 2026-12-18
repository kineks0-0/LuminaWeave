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
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.ui.chat.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import kotlin.test.*

class MessageDisplayTest {
    @Test
    fun displayTracksTextRulesAndDepth() {
        val chat = AppState(false).current
        val display = MessageDisplay(chat)
        val message = ChatMessage(1, 0, false, "原始正文")
        val entry = display.entry(message, 0)
        assertEquals(message.text, entry.text.value)
        chat.library.globalScripts = listOf(RegexScript(name = "替换", find = "原始", replace = "最新",
            targets = listOf(Target.Reply.code), markdownOnly = true, maxDepth = 0))
        assertSame(entry, display.entry(message, 0))
        assertEquals("最新正文", entry.text.value)
        assertEquals(message.text, display.entry(message, 1).text.value)
        assertEquals("编辑", display.entry(message.copy(text = "编辑"), 1).text.value)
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
            settle()
            for (i in 1..30) {
                wheel(-50f)
                if (firstBlock() == null) break
            }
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
