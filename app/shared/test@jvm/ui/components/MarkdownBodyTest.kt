package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withEmptyDatabase
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.ui.chat.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.test.*

class MarkdownBodyTest {
    private var time = 0L

    private fun ImageComposeScene.frame(): List<String> {
        render(time++ * 16_666_667L).close()
        return semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    }

    private fun ImageComposeScene.awaitLine(expected: String): List<String> {
        repeat(100) {
            val lines = frame()
            if (lines.any { it.trim() == expected }) return lines
            Thread.sleep(10)
        }
        return frame()
    }

    @Test
    fun quoteMarkersAreHiddenAndHtmlStaysLiteral() {
        val html = "<div>原文</div>"
        val source = "> 第一行\n> 第二行\n\n> > 嵌套引用\n\n$html"
        ImageComposeScene(380, 600) {
            MarkdownBody(source, Modifier, ReplyMessageStyle)
        }.use { scene ->
            val lines = scene.awaitLine("嵌套引用")
            assertEquals(listOf("第一行\n第二行", "嵌套引用", html), lines)
        }
    }

    @Test
    fun streamingReplacesOnlyVisibleBlocksAndResetsOnRewrite() {
        for (animation in StreamingAnimation.entries) {
            var text by mutableStateOf("> **第一段**\n\n第二段\n\n末尾")
            ImageComposeScene(380, 600) {
                CompositionLocalProvider(LocalStreamingAnimation provides animation) {
                    StreamingReplyText(text, 1)
                }
            }.use { scene ->
                val shown = scene.awaitLine("第一段")
                assertTrue("第一段" in shown, shown.toString())
                assertFalse(shown.any { '>' in it })
                assertEquals("第一段第二段末尾", shown.joinToString("").filter { it.isLetter() })
                text = "**改**\n\n新段落\n\n新的末尾"
                val updated = scene.awaitLine("改")
                assertTrue("改" in updated, updated.toString())
                assertEquals("改新段落新的末尾", updated.joinToString("").filter { it.isLetter() })
            }
        }
    }

    @Test
    fun pacedStreamDoesNotRevealFutureText() {
        var source by mutableStateOf("**第一段**\n\n")
        val progress = mutableIntStateOf(0)
        ImageComposeScene(380, 600) {
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                StreamingReplyText(source, 1, progress = progress)
            }
        }.use { scene ->
            scene.frame()
            source += "第二段\n\n末尾"
            repeat(4) { scene.frame() }
            assertTrue(progress.intValue < 7)
            assertFalse(scene.frame().any { "第二段" in it })
            repeat(60) { scene.frame() }
            assertTrue("第一段" in scene.frame())
            source += "新增内容"
            repeat(60) { scene.frame() }
            assertEquals("第一段第二段末尾新增内容", scene.frame().joinToString("").filter { it.isLetter() })
        }
    }

    @Test
    fun fadingReusesTailTextAndKeepsTheInlineCursor() {
        val text = "沿岸路灯".repeat(60)
        ImageComposeScene(380, 600) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Fade) {
                StreamingReplyText(text, 1)
            }
        }.use { scene ->
            val frames = List(20) {
                scene.frame()
                scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.single()
            }
            val first = frames.first()
            assertEquals(text + "●", first.text)
            val cursor = first.getStringAnnotations(0, first.length).single()
            for (frame in frames) {
                assertSame(first.text, frame.text)
                assertEquals(cursor, frame.getStringAnnotations(0, frame.length).single())
            }
            val opacity = frames.map { it.spanStyles.firstOrNull()?.item?.color?.alpha ?: 1f }
            assertTrue(opacity.distinct().size > 2)
            assertEquals(1f, opacity.last())
        }
    }

    @Test
    fun blurRevealOnlyAnimatesNewTextAndClearsAfterSettling() {
        var text by mutableStateOf("夜风")
        val progress = mutableIntStateOf(text.length)
        ImageComposeScene(240, 80) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Blur) {
                StreamingReplyText(text, 1, progress = progress)
            }
        }.use { scene ->
            fun pixels() = scene.render(time++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap() }
            val before = pixels()
            text += "穿过长廊"
            repeat(10) { scene.frame() }
            val middle = pixels()
            repeat(20) { scene.frame() }
            val after = pixels()
            // 旧字不动，新字在最终字形外有扩散的半透明像素。
            for (x in 0..20) for (y in 0..30) assertEquals(before[x, y], middle[x, y])
            assertTrue((48..99).any { x -> (0..32).any { y ->
                middle[x, y].alpha > .03f && after[x, y].alpha == 0f
            } })
            assertTrue((48..99).any { x -> (0..32).any { y -> after[x, y].alpha > .9f } })
            assertEquals(listOf(text + "●"), scene.frame())
        }
    }

    @Test
    fun appendingWhileFocusingPreservesEveryFrameOfTheFirstGlyph() {
        fun frames(append: Boolean): List<List<Float>> {
            var text by mutableStateOf("")
            return ImageComposeScene(320, 80) {
                CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Blur) {
                    StreamingReplyText(text, 1)
                }
            }.use { scene ->
                scene.frame()
                // 空白隔开后续字形的扩散区域，单独比较首字的透明度。
                text = "灯            "
                List(36) { frame ->
                    if (append && frame > 0 && frame % 3 == 0) text += "夜"
                    scene.render(time++ * 16_666_667L).use {
                        val pixels = it.toComposeImageBitmap().toPixelMap()
                        List(20 * 36) { i -> pixels[i % 20, i / 20].alpha }
                    }
                }
            }
        }
        val single = frames(false)
        val continuous = frames(true)
        assertTrue(single.distinct().size > 10)
        for (i in single.indices) assertTrue(single[i] == continuous[i], "首字在第 ${i + 1} 帧发生变化")
    }

    @Test
    fun blurReflowsWhenTheActiveTailShrinks() {
        var text by mutableStateOf("风".repeat(39))
        ImageComposeScene(240, 320) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Blur) {
                StreamingReplyText(text, 1)
            }
        }.use { scene ->
            repeat(4) { scene.frame() }
            repeat(4) {
                text += "夜".repeat(6)
                repeat(5) { scene.frame() }
                text = "灯".repeat(33)
                assertEquals(listOf(text + "●"), scene.frame())
                text += "风".repeat(6)
                repeat(4) { scene.frame() }
            }
        }
    }

    @Test
    fun pacedHtmlKeepsSlotOrderAndNeverSplitsEmoji() {
        var source by mutableStateOf("  左😀  $HtmlSlot  右🌙  $HtmlSlot 完")
        ImageComposeScene(380, 600) {
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                StreamingReplyText(source, 1)
            }
        }.use { scene ->
            fun visible() = scene.frame().joinToString("").replace("</> HTML", "|").replace("●", "").trim()
            val result = "左😀|右🌙|完"
            repeat(90) {
                val shown = visible()
                assertTrue(result.startsWith(shown), shown)
                assertFalse(shown.lastOrNull()?.isHighSurrogate() == true)
            }
            assertEquals(result, visible())
            source = "改写🌿"
            repeat(3) { visible() }
            assertEquals("改写🌿", visible())
        }
    }

    @Test
    fun streamingTableRendersCompletedRowsBeforeTheNextRowFinishes() {
        val location = "山间小镇的街角有一家开了很多年的旧书店，窗台上摆满了鲜花。"
        var source by mutableStateOf("| 状态栏 |\n| :--- |\n| $location |\n| 第二")
        ImageComposeScene(320, 640) {
            StreamingReplyText(source, 1)
        }.use { scene ->
            val first = scene.awaitLine(location).map { it.trim() }
            assertTrue("状态栏" in first && location in first, first.toString())
            val cell = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.trim() == location
            }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(cell.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
            assertTrue(layouts.single().lineCount > 1 && !layouts.single().hasVisualOverflow)
            assertTrue(first.last().contains("第二"))
            source += "个地点 |\n"
            val rows = scene.awaitLine("第二个地点").map { it.trim() }
            assertEquals(listOf("状态栏", location, "第二个地点"), rows.take(3))
            assertFalse(rows.any { '|' in it })
            source += "\n正文"
            repeat(5) { scene.frame() }
            val finished = scene.frame().map { it.trim() }
            assertEquals(rows.take(3), finished.take(3))
            assertTrue(finished.last().contains("正文"))
        }
    }

    @Test
    fun blankLinesInStatusTableWorkDuringStreamingAndInHistory() {
        val source = "| 💠 状态栏 💠 |\n\n| :--- |\n\n| 第一行 |\n\n| 第二行 |"
        val literal = "```md\n$source\n```\n\n| 普通段落 |\n\n| 另一段 |"
        assertEquals(literal, tableDisplayText(literal))
        assertEquals(source.length, tableDisplayText(source).length)
        var streaming by mutableStateOf(true)
        var text by mutableStateOf(source.substringBefore("第二行"))
        ImageComposeScene(360, 800) {
            if (streaming) StreamingReplyText(text, 1)
            else MarkdownBody(text, Modifier, ReplyMessageStyle)
        }.use { scene ->
            assertTrue(scene.awaitLine("第一行").any { it.trim() == "第一行" })
            text = "$source\n\n---\n\n正文"
            val rows = listOf("💠 状态栏 💠", "第一行", "第二行")
            assertEquals(rows, scene.awaitLine("第二行").map { it.trim() }.take(3))
            streaming = false
            for (i in 1..100) {
                if (scene.frame().any { it.trim() == "第二行" }) break
                Thread.sleep(10)
            }
            assertEquals(rows + "正文", scene.frame().map { it.trim() })
        }
    }

    @Test
    fun longMarkdownKeepsSingleBreakTableAndFence() {
        val code = "code line\n".repeat(180)
        val source = "**开头**\n下一行\n\n```\n$code```\n\n| 左 | 右 |\n|---|---|\n| 甲 | 乙 |"
        for (dark in listOf(false, true)) {
            ImageComposeScene(420, 900, density = Density(1f, 1.3f)) {
                LuminaTheme(dark) { MarkdownBody(source, Modifier, ReplyMessageStyle) }
            }.use { scene ->
                var lines = scene.frame()
                for (i in 1..100) {
                    if ("开头\n下一行" in lines) break
                    Thread.sleep(10)
                    lines = scene.frame()
                }
                assertTrue("开头\n下一行" in lines, lines.firstOrNull()?.take(60))
                assertTrue(lines.any { it.trimEnd() == code.trimEnd() })
                assertTrue(lines.map { it.trim() }.containsAll(listOf("左", "右", "甲", "乙")), lines.map { it.take(16) }.toString())
            }
        }
    }

    @Test
    fun imagePreferenceSurvivesRestart() = withEmptyDatabase { path ->
        reopen(path) {
            assertTrue(it.markdownImages)
            it.changeMarkdownImages(false)
        }
        reopen(path) { assertFalse(it.markdownImages) }
    }

    @Test
    fun remoteImageRequestsFollowSetting() {
        val png = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(1440, 720, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, png.size.toLong())
            exchange.responseBody.use { it.write(png) }
        }
        server.start()
        try {
            var enabled by mutableStateOf(false)
            val url = "http://127.0.0.1:${server.address.port}/image.png"
            val body = "正文\n\n![示例]($url)"
            val cache = requireNotNull(SingletonImageLoader.get(PlatformContext.INSTANCE).memoryCache)
            val render = RenderCache()
            fun decoded() = cache.keys.firstOrNull { it.key == url }?.let { cache[it]?.image }
            ImageComposeScene(360, 480) {
                CompositionLocalProvider(LocalMarkdownImages provides enabled, LocalRenderCache provides render) {
                    MarkdownBody(body, Modifier, ReplyMessageStyle)
                }
            }.use { scene ->
                repeat(20) { scene.frame(); Thread.sleep(10) }
                assertEquals(0, requests.get())
                enabled = true
                for (i in 1..150) {
                    if (render.imageSizes.prepared(url) != null) break
                    scene.frame()
                    Thread.sleep(10)
                }
                assertTrue(requests.get() > 0)
                assertEquals(androidx.compose.ui.geometry.Size(360f, 180f), render.imageSizes.prepared(url))
                assertEquals(360, decoded()?.width)
                assertEquals(180, decoded()?.height)
                assertTrue("正文" in scene.frame())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun spacedRowsOnlyAppendToTheParsedPrefix() {
        val source = "**正文**\n\n| 状态栏 |\n\n| :--- |\n\n| 第一项 |\n\n| 第二项 |\n\n后文\n"
        var parsed = ""
        for (i in source.indices) {
            val complete = source.substring(0, source.lastIndexOf('\n', i) + 1)
            val next = streamingInput(complete)
            assertTrue(next.startsWith(parsed), "第 $i 个字符改写了前文")
            parsed = next
        }
        assertEquals(tableDisplayText(source), parsed)
    }

    @Test
    fun neighboringTablesKeepTheirOwnHeaders() {
        val first = "| 状态 |\n| --- |\n| 甲 |"
        val second = "| 角色 |\n| --- |\n| 乙 |"
        val source = "$first\n\n$second"
        assertEquals(source, tableDisplayText(source))
        val spaced = source.replace("\n| ---", "\n\n| ---")
        assertEquals(source.replace("\n| ---", " \n| ---"), tableDisplayText(spaced))
    }

    @Test
    fun markdownSurroundsTavernPage() {
        val html = "<html>正文</html>"
        val url = "https://example.org/dock"
        val source = "**前文**\n$html\n[*后文*]($url)"
        val start = source.indexOf(html)
        val page = TavernPage(start until start + html.length, html)
        var ready = 0
        ImageComposeScene(380, 640) {
            TavernMessage(MessageDisplay.Prepared(source, listOf(page)), ChatMessage(1, 0, false, source), "测试", null,
                Modifier, onReady = { ready++ }) { false }
        }.use { scene ->
            for (i in 1..100) {
                val labels = scene.frame()
                if ("前文" in labels && "后文" in labels) break
                Thread.sleep(10)
            }
            val labels = scene.frame()
            assertTrue(labels.containsAll(listOf("前文", "查看页面", "后文")), labels.toString())
            val paragraphs = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            assertTrue(paragraphs.single { it.text == "前文" }.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
            val link = paragraphs.single { it.text == "后文" }.let { it.getLinkAnnotations(0, it.length).single() }
            assertEquals(url, assertIs<LinkAnnotation.Url>(link.item).url)
            assertEquals(1, ready)
        }
    }

    @Test
    fun excerptAndPlainText() {
        assertEquals("你好", markdownExcerpt("**你好**"))
        assertEquals("旅人\n正文", markdownExcerpt("# 旅人\n\n正文"))
        assertEquals("旅人\n诗人", markdownExcerpt("- 旅人\n- 诗人"))
        for (line in listOf("普通消息\n第二行", "Time: 12:00", "2026-12-20", "Hello. World.", "1 + 2 = 3")) {
            assertFalse(hasMarkdown("$line\n".repeat(200)), line)
        }
        for (line in listOf("1. 有序", "- 列表", "标题\n===", "a | b\n---|---", "https://example.com")) {
            assertTrue(hasMarkdown(line), line)
        }
    }
}
