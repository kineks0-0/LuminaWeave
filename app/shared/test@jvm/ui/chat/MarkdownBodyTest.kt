package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withEmptyDatabase
import com.mikepenz.markdown.model.State as MarkdownState
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.ui.chat.components.message.*
import io.github.kineks0_0.luminaweave.ui.render.*
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.render.animation.rememberReplyTransition
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernPage
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.runBlocking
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
    fun renderedMarkdownStaysVisibleAcrossRewritesAndHtmlBoundaries() {
        var text by mutableStateOf("**标题**\n\n原文\n\n尾")
        ImageComposeScene(380, 800) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.None) {
                StreamingReplyText(text, 1)
            }
        }.use { scene ->
            assertTrue("标题" in scene.awaitLine("标题"))
            fun update(next: String, expected: String) {
                text = next
                repeat(100) {
                    val lines = scene.frame()
                    assertEquals(1, lines.count { it == "标题" }, lines.toString())
                    assertFalse(lines.any { "**标题**" in it }, lines.toString())
                    if (expected in lines) return
                    Thread.sleep(10)
                }
                fail("未显示 $expected")
            }
            update("**标题**\n\n改写后的正文\n\n**末行**", "改写后的正文")
            update("$text${HtmlSlot}下一段", "末行")
            update("$text\n\n**后文**${HtmlSlot}继续", "后文")
            assertEquals(2, scene.frame().count { it == "</> HTML" })
        }
    }

    @Test
    fun separatingAdjacentTablesNeverExposesEarlierMarkdown() {
        var text by mutableStateOf("**标题**\n\n| 状态 |\n| --- |\n| 第一 |\n\n| 第二 |\n")
        ImageComposeScene(380, 800) {
            StreamingReplyText(text, 1)
        }.use { scene ->
            assertTrue(scene.awaitLine("第二").any { it.trim() == "第二" })
            text += "| --- |\n| 第三 |\n"
            repeat(100) {
                val lines = scene.frame().map { it.trim() }
                assertTrue("标题" in lines && "第一" in lines, lines.toString())
                if ("第三" in lines) return
                Thread.sleep(10)
            }
            fail("未显示第二张表格")
        }
    }

    @Test
    fun pacedStreamDoesNotRevealFutureText() {
        val parser = StreamParser()
        var content by mutableStateOf(parser.prepare("**第一段**\n\n"))
        val playback = ReplyPlayback()
        ImageComposeScene(380, 600) {
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                StreamingReplyText(content, playback, 1, Modifier, null, null) {}
            }
        }.use { scene ->
            scene.frame()
            content = parser.prepare(content.text + "第二段\n\n末尾")
            repeat(4) { scene.frame() }
            assertTrue(playback.progress.intValue < 7)
            assertFalse(scene.frame().any { "第二段" in it })
            repeat(60) { scene.frame() }
            assertTrue("第一段" in scene.frame())
            content = parser.prepare(content.text + "新增内容")
            repeat(60) { scene.frame() }
            assertEquals("第一段第二段末尾新增内容", scene.frame().joinToString("").filter { it.isLetter() })
        }
    }

    @Test
    fun rewriteKeepsDisplayedTextAndPacesTheNewSuffix() {
        for (animation in StreamingAnimation.entries) {
            var text by mutableStateOf("她走进书店。")
            val progress = mutableIntStateOf(0)
            ImageComposeScene(380, 600) {
                CompositionLocalProvider(LocalSmoothStreaming provides true, LocalStreamingAnimation provides animation) {
                    StreamingReplyText(text, 1, progress = progress, transition = rememberReplyTransition(1))
                }
            }.use { scene ->
                repeat(40) { scene.frame() }
                assertEquals(text.length, progress.intValue)
                text = "她走进旧书店。门铃响了。"
                val first = scene.frame().joinToString("")
                assertTrue(first.startsWith("她走进旧书店。") && "门" !in first, first)
                assertEquals(7, progress.intValue)
                val steps = (1..45).map { scene.frame(); progress.intValue }
                assertTrue(steps.any { it in 8 until text.length }, steps.toString())
                assertEquals(text.length, steps.last())
                text = "她走进书店。门铃响了。"
                val last = scene.frame().first()
                assertTrue(last.startsWith(text), "$animation $last")
                assertEquals(text.length, progress.intValue)
            }
        }
    }

    @Test
    fun burstFollowsVisualLinesAtDifferentWidths() {
        val source = "沿岸路灯渐次亮起夜风拂过石桥河面映出细碎微光".repeat(3)
        for (width in listOf(156, 300)) {
            val progress = mutableIntStateOf(0)
            lateinit var layout: TextLayoutResult
            ImageComposeScene(width, 600) {
                CompositionLocalProvider(LocalSmoothStreaming provides true, LocalStreamingAnimation provides StreamingAnimation.Blur) {
                    StreamingReplyText(source, 1, progress = progress, reasoning = width == 156) { layout = it }
                }
            }.use { scene ->
                val steps = List(65) { scene.frame(); progress.intValue }.distinct().filter { it > 0 }
                val ends = (0 until layout.lineCount).map { layout.getLineEnd(it).coerceAtMost(source.length) }.distinct()
                assertTrue(ends.size > 2)
                assertEquals(ends, steps)
            }
        }
    }

    @Test
    fun pacedTextTracksElapsedTimeAcrossRefreshRates() {
        fun sample(fps: Int): List<Int> {
            val progress = mutableIntStateOf(0)
            var text by mutableStateOf("沿岸的路灯渐次亮起")
            return ImageComposeScene(800, 180) {
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    StreamingReplyText(text, 1, progress = progress)
                }
            }.use { scene ->
                buildList {
                    for (frame in 0..fps) {
                        if (frame == fps / 5) text += "夜风拂过石桥"
                        if (frame == fps / 2) text += "河面映出细碎微光"
                        scene.render((frame + 1) * 1_000_000_000L / fps).close()
                        if (frame % (fps / 10) == 0) add(progress.intValue)
                    }
                    assertEquals(text.length, last())
                }
            }
        }
        val normal = sample(60)
        val fast = sample(120)
        assertTrue(normal.zip(fast).all { (a, b) -> kotlin.math.abs(a - b) <= 1 }, "$normal / $fast")
    }

    @Test
    fun fastPacketsShareAWindowAndSlowPacketsReturnToCharacters() {
        var source by mutableStateOf("第一行")
        val progress = mutableIntStateOf(0)
        ImageComposeScene(380, 600) {
            CompositionLocalProvider(LocalSmoothStreaming provides true) {
                StreamingReplyText(source, 1, progress = progress)
            }
        }.use { scene ->
            repeat(3) { scene.frame() }
            source += "\n"
            val boundary = source.length
            repeat(2) { scene.frame() }
            source += "第二行"
            val burst = List(24) { scene.frame(); progress.intValue }.distinct()
            assertEquals(listOf(boundary, source.length), burst.filter { it >= boundary })
            val before = source.length
            source += "渐渐亮起"
            val slow = List(20) { scene.frame(); progress.intValue }.distinct()
            assertEquals((before..source.length).toList(), slow)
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

    private fun ImageComposeScene.cell(text: String): SemanticsNode {
        val label = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).single {
            it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.trim() == text
        }
        return generateSequence(label) { it.parent }.first { SemanticsProperties.CollectionItemInfo in it.config }
    }

    @Test
    fun preparedMarkdownNeverExposesCharactersPastThePlaybackPosition() {
        val source = "# 城市\n\n**沿岸**路灯\n\n> 海风拂过\n\n| 地点 | 时间 |\n| --- | --- |\n| 旧书店 | 入夜 |"
        val document = assertNotNull(StreamParser().prepare(source).parts.first().document)
        var end by mutableIntStateOf(0)
        ImageComposeScene(320, 640) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.None) {
                StreamingMarkdown(document, source, ReplyMessageStyle, 0, end, 0, 0, null)
            }
        }.use { scene ->
            for (index in 1..source.length) {
                end = index
                val labels = scene.frame()
                assertEquals(source.take(index).filter(Char::isLetter), labels.joinToString("").filter(Char::isLetter),
                    "第 $index 个字符 $labels")
                assertFalse(labels.any { '|' in it || "**" in it }, labels.toString())
                if (index == source.indexOf("地点") + 2 || index == source.length) {
                    val table = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                        .mapNotNull { it.config.getOrNull(SemanticsProperties.CollectionInfo) }.single()
                    assertEquals(2, table.columnCount)
                    assertEquals(if (index == source.length) 2 else 1, table.rowCount)
                }
            }
        }
    }

    @Test
    fun partialInlineCodeAndLinksHideTheirDelimitersAndDestination() {
        val source = "准备 `open` [查看详情](https://example.invalid/path) 完成"
        val document = assertNotNull(StreamParser().prepare(source).parts.first().document)
        var end by mutableIntStateOf(0)
        ImageComposeScene(340, 240) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.None) {
                StreamingMarkdown(document, source, ReplyMessageStyle, 0, end, 0, 0, null)
            }
        }.use { scene ->
            for (index in 1..source.length) {
                end = index
                val text = scene.frame().joinToString("")
                val expected = source.take(index).substringBefore('(') + source.take(index).substringAfter(')', "")
                assertEquals(expected.filter(Char::isLetter), text.filter(Char::isLetter), "第 $index 个字符 $text")
                assertFalse(text.any { it in "`[]()" }, text)
            }
        }
    }

    @Test
    fun fencedCodeRevealsTheCurrentLineAndKeepsItWhenInterrupted() = runBlocking {
        val start = "```kotlin\n"
        val body = "val one = 1\nval two = 2"
        val complete = start + body + "\n```"
        val document = assertNotNull(StreamParser().prepare(complete).parts.first().document)
        val interrupted = prepareMarkdown(start + body, null)
        var end by mutableIntStateOf(0)
        ImageComposeScene(380, 300) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.None) {
                if (end < 0) MarkdownBody(start + body, Modifier, ReplyMessageStyle, document = interrupted)
                else StreamingMarkdown(document, complete, ReplyMessageStyle, 0, end, 0, 0, null)
            }
        }.use { scene ->
            for (index in 1..body.length) {
                end = start.length + index
                assertEquals(body.take(index).trimEnd(), scene.frame().joinToString("").trimEnd(), "第 $index 个字符")
            }
            end = -1
            assertEquals(body, scene.frame().single().trimEnd())
        }
    }

    @Test
    fun referenceLabelsCanStopAtEveryCharacter() {
        val line = "看[书店]和[门廊][地点]"
        val source = "$line\n\n[书店]: https://example.invalid/a\n[地点]: https://example.invalid/b"
        val document = assertNotNull(StreamParser().prepare(source).parts.first().document)
        var end by mutableIntStateOf(0)
        ImageComposeScene(320, 240) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.None) {
                StreamingMarkdown(document, source, ReplyMessageStyle, 0, end, 0, 0, null)
            }
        }.use { scene ->
            for (index in 1..line.length) {
                end = index
                val text = scene.frame().joinToString("")
                assertEquals(line.take(index).substringBefore("][").filter(Char::isLetter),
                    text.filter(Char::isLetter), "第 $index 个字符 $text")
            }
        }
    }

    @Test
    fun recognizingATableOnlyReplacesTheVisibleHeaderOnce() {
        val parser = StreamParser()
        val heading = "**开头**\n\n"
        val source = heading + "| 地点 | 时刻 |"
        val before = parser.prepare(source).parts.first().document
        val table = source + "\n| --- | --- |\n| 入口 |"
        val recognized = assertNotNull(parser.prepare(table).parts.first().document)
        assertNull(recognized.recognized(before, heading.length))
        assertEquals(heading.length until source.length, recognized.recognized(before, source.length))
        val longer = assertNotNull(parser.prepare("$table 夜晚 |").parts.first().document)
        assertNull(longer.recognized(recognized, table.length))
    }

    @Test
    fun halfRowKeepsColumnWidthAndRevealsOnlyTheArrivedCells() {
        for (width in listOf(288, 480)) {
            var source by mutableStateOf("| 地点 | 时间 |")
            ImageComposeScene(width, 600) {
                LuminaTheme(dark = width == 288) { StreamingReplyText(source, 1) }
            }.use { scene ->
                assertTrue(scene.awaitLine(source).contains(source))
                source += "\n| --- | --- |\n| 第二"
                val first = scene.awaitLine("第二")
                assertFalse(first.any { '|' in it }, first.toString())
                val left = scene.cell("第二")
                assertEquals(1, left.config[SemanticsProperties.CollectionItemInfo].rowIndex)
                assertEquals(0, left.config[SemanticsProperties.CollectionItemInfo].columnIndex)
                val bounds = left.boundsInRoot
                assertEquals(scene.cell("地点").size.width, left.size.width)
                source += "个地点 | 夜"
                assertTrue(scene.awaitLine("夜").any { it.trim() == "第二个地点" })
                val continued = scene.cell("第二个地点")
                assertEquals(bounds.left, continued.boundsInRoot.left)
                assertEquals(bounds.right, continued.boundsInRoot.right)
                val right = scene.cell("夜")
                assertEquals(1, right.config[SemanticsProperties.CollectionItemInfo].columnIndex)
                assertTrue(right.boundsInRoot.left >= bounds.right)
            }
        }
    }

    @Test
    fun tableCellStylesMatchAtHandoff() = runBlocking {
        val text = "| 地点 | 时刻 |\n| --- | --- |\n| 门廊 | 傍晚 |\n| **旧**书店 | 入夜 |"
        val document = prepareMarkdown(text, null)
        val style = ReplyMessageStyle.copy(color = Palette.Gray950)
        var live by mutableStateOf(true)
        ImageComposeScene(380, 360) {
            if (live) StreamingMarkdown(document, text, style, 0, text.length, text.length, 0, null)
            else MarkdownBody(text, Modifier, style, document = document)
        }.use { scene ->
            fun styles() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.spanStyles }
            val labels = scene.frame().map { it.trim() }
            assertEquals(listOf("地点", "时刻", "门廊", "傍晚", "旧书店", "入夜"), labels)
            val preview = styles()
            live = false
            assertEquals(labels, scene.frame().map { it.trim() })
            for ((before, after) in preview.zip(styles())) {
                val base = before.first()
                assertEquals(Color.Unspecified, base.item.color)
                assertEquals(after.first(), base.copy(item = base.item.copy(color = style.color)))
                assertEquals(after.drop(1), before.drop(1))
            }
        }
    }

    @Test
    fun interruptedTableKeepsTheWidthOfTheUnfinishedRow() = runBlocking {
        val text = "| 地点 | 时间 |\n| --- | --- |\n| 第二"
        val preview = StreamParser().prepare(text)
        val final = prepareMarkdown(text, null)
        var live by mutableStateOf(true)
        ImageComposeScene(280, 480) {
            if (live) StreamingReplyText(preview, remember { ReplyPlayback() }, 1, Modifier, null, null) {}
            else MarkdownBody(text, Modifier, ReplyMessageStyle, document = final)
        }.use { scene ->
            scene.frame()
            val width = scene.cell("第二").size.width
            live = false
            scene.frame()
            assertEquals(width, scene.cell("第二").size.width)
            assertEquals(scene.cell("地点").size.width, scene.cell("第二").size.width)
        }
    }

    @Test
    fun narrowTableKeepsTheSelectedColumnThroughAppendAndHandoff() = runBlocking {
        val start = "| 地点 | 时刻 |\n| --- | --- |\n| 入口 | 傍晚 |\n| 第二"
        val end = start + "个地点 | 入夜 |"
        val parser = StreamParser()
        val playback = ReplyPlayback()
        val scrolls = mutableMapOf<Pair<Int, Int>, ScrollState>()
        var preview by mutableStateOf<MessageDisplay.Prepared?>(parser.prepare(start))
        val final = prepareMarkdown(end, null)
        ImageComposeScene(210, 460) {
            CompositionLocalProvider(LocalBlockScrolls provides scrolls) {
                val content = preview
                if (content != null) StreamingReplyText(content, playback, 1, Modifier, null, null) {}
                else MarkdownBody(end, Modifier, ReplyMessageStyle, document = final)
            }
        }.use { scene ->
            fun secondColumn(): Float {
                repeat(4) { scene.frame() }
                return scene.cell("时刻").positionInRoot.x
            }
            val origin = secondColumn()
            val scroll = scrolls.values.single()
            assertTrue(scroll.maxValue > 0)
            scroll.scrollTo(scroll.maxValue)
            val selected = secondColumn()
            assertTrue(selected < origin)
            preview = parser.prepare(end)
            assertEquals(selected, secondColumn())
            preview = null
            assertEquals(selected, secondColumn())
        }
    }

    @Test
    fun completingACellOnlyFadesInNewGlyphs() {
        val parser = StreamParser()
        val start = "| 地点 | 时刻 |\n| --- | --- |\n| 第二"
        var content by mutableStateOf(parser.prepare(start))
        val playback = ReplyPlayback()
        ImageComposeScene(380, 360) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Blur) {
                StreamingReplyText(content, playback, 1, Modifier, null, null) {}
            }
        }.use { scene ->
            fun pixels() = scene.render(time++ * 16_666_667L).use { it.toComposeImageBitmap().toPixelMap() }
            repeat(40) { pixels() }
            val before = pixels()
            val first = scene.cell("第二").boundsInRoot
            content = parser.prepare("${start}个地点 | 夜")
            val next = pixels()
            repeat(40) { pixels() }
            val final = pixels()
            val completed = scene.cell("第二个地点").boundsInRoot
            assertEquals(first, completed)
            var ink = 0
            var additions = 0
            for (x in first.left.toInt() until first.right.toInt()) for (y in first.top.toInt() until first.bottom.toInt()) {
                if (before[x, y] != final[x, y]) additions++
                if (before[x, y] != before[first.left.toInt(), y]) ink++
                assertEquals(before[x, y], next[x, y], "首帧保留第二，新增的字尚未出现 $x,$y")
            }
            assertTrue(ink > 0 && additions > 0)
        }
    }

    @Test
    fun snapshotsKeepTheirOwnTextAndOnlyReparseTheOpenEnd() {
        val parser = StreamParser()
        val source = "**开头**\n\n| 地点 |\n| --- |\n| 第二"
        val first = parser.prepare(source)
        val original = assertIs<MarkdownState.Success>(first.parts.first().document?.state)
        val next = parser.prepare(source + "个地点 |")
        val updated = assertIs<MarkdownState.Success>(next.parts.first().document?.state)
        assertSame(original.node.children.first(), updated.node.children.first())
        assertSame(original.referenceLinkHandler, updated.referenceLinkHandler)
        assertEquals(source, original.content)
        assertEquals(source.length, original.node.children.last().endOffset)
        assertEquals(next.text.length, updated.node.children.last().endOffset)
        val withPage = parser.prepare("${next.text}${HtmlSlot}**后文**")
        assertSame(updated, withPage.parts.first().document?.state)
        val rewritten = parser.prepare("**改写**${HtmlSlot}**后文**")
        assertEquals("**改写**", assertIs<MarkdownState.Success>(rewritten.parts.first().document?.state).content)
        assertSame(withPage.parts.last().document, rewritten.parts.last().document)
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
            assertEquals("第二", first[2])
            assertFalse(first.any { '|' in it })
            val half = scene.cell("第二")
            assertEquals(2, half.config[SemanticsProperties.CollectionItemInfo].rowIndex)
            assertEquals(0, half.config[SemanticsProperties.CollectionItemInfo].columnIndex)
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
