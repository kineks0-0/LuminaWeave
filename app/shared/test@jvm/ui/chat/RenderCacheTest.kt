package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.use
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.render.signature
import io.github.kineks0_0.luminaweave.domain.chat.CardSize
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageItem
import io.github.kineks0_0.luminaweave.ui.chat.components.message.ReplyPlayback
import io.github.kineks0_0.luminaweave.ui.render.*
import io.github.kineks0_0.luminaweave.ui.theme.ReplyMessageStyle
import kotlinx.coroutines.*
import kotlin.test.*

class RenderCacheTest {
    @Test
    fun renderStateLoadsOffTheCompositionThread() = runBlocking {
        val loaded = CompletableDeferred<Boolean>()
        ImageComposeScene(360, 640) {
            val ui = Thread.currentThread()
            val result = renderState(Unit, "key") { Thread.currentThread() !== ui }
            result.value?.let { loaded.complete(it) }
        }.use { scene ->
            var time = 0L
            withTimeout(3000) {
                while (!loaded.isCompleted) {
                    scene.render(time++ * 16_666_667L).close()
                    delay(2)
                }
            }
            assertTrue(loaded.await())
        }
    }

    @Test
    fun publishedResultsTrackReplacementAndMultipleEvictions() = runBlocking {
        val stage = RenderStage<String, String>(4, publish = true) { _, value -> value.length }
        for (key in listOf("a", "b", "c", "d")) stage.store(key, key, 0)
        stage.read("b")
        stage.store("a", "new", 0)
        assertEquals("new", stage.prepared("a"))
        assertEquals("b", stage.prepared("b"))
        assertNull(stage.prepared("c"))
        assertNull(stage.prepared("d"))
    }

    @Test
    fun busyStageDoesNotBlockSnapshotsOrOtherStages() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val stage = RenderStage<String, String>(4, publish = true) { _, value ->
            if (value == "new") {
                started.complete(Unit)
                release.await()
            }
            1
        }
        val other = RenderStage<String, String>(4) { _, _ -> 1 }
        stage.store("key", "old", 0)
        val writer = launch { stage.store("key", "new", 0) }
        try {
            started.await()
            assertEquals("old", stage.prepared("key"))
            withTimeout(3000) {
                other.store("key", "other", 0)
                assertEquals("other", other.read("key"))
            }
        } finally {
            release.countDown()
        }
        writer.join()
        assertEquals("new", stage.prepared("key"))
    }

    @Test
    fun evictsLeastRecentlyUsedAndSkipsOversizedEntries() = runBlocking {
        val stage = RenderStage<String, String>(4) { key, _ -> key.length }
        for (key in listOf("aa", "bb", "aa", "cc", "too large")) stage.compute(key) { key }
        assertEquals(1, stage.hits)
        assertEquals("aa", stage.read("aa"))
        assertNull(stage.read("bb"))
        assertEquals("cc", stage.read("cc"))
        assertNull(stage.read("too large"))
    }

    @Test
    fun backgroundCacheSharesWorkAndPublishesOnlyCompletedResults() = runBlocking {
        val caller = Thread.currentThread()
        val stage = RenderStage<String, String>(32, publish = true) { _, value ->
            assertNotSame(caller, Thread.currentThread())
            value.length
        }
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val owner = async {
            stage.compute("a") {
                assertNotSame(caller, Thread.currentThread())
                started.complete(Unit)
                release.await()
                "第一条"
            }
        }
        started.await()
        val followers = List(12) { async(Dispatchers.Default) { stage.compute("a") { error("重复计算") } } }
        assertNull(stage.prepared("a"))
        assertEquals("第二条", withTimeout(3000) { stage.compute("b") { "第二条" } })
        release.complete(Unit)
        assertEquals("第一条", owner.await())
        assertTrue(followers.awaitAll().all { it == "第一条" })
        assertEquals("第一条", stage.prepared("a"))
        assertEquals(2, stage.misses)
    }

    @Test
    fun effectiveRulesSurviveNavigationAndDepthChanges() = runBlocking {
        val cache = RenderCache()
        val chat = AppState(false).current
        val rule = RegexScript(find = "正文", replace = "<div>甲</div>", maxDepth = 2)
        chat.library.globalScripts = listOf(rule)
        val message = ChatMessage(1, 0, false, "正文")
        val frontend = readTavernFrontend()
        val first = MessageDisplay(chat, cache).entry(message, 0)
        val pages = first.pages(frontend, first.text(), "测试")
        val second = MessageDisplay(chat, cache).entry(message, 2)
        assertEquals(rule.replace, second.text())
        assertEquals(1, cache.regex.hits)
        assertEquals(frontend.signature(rule.replace), pages.single().sourceSignature)
        assertSame(pages, second.cached(frontend, second.text()))
        chat.library.globalScripts = listOf(rule.copy(find = "正[文]"))
        assertSame(pages, second.cached(frontend, second.text()))
        assertEquals(2, cache.regex.misses)
        assertNull(second.cached(frontend.copy(script = frontend.script + "\n"), second.text()))
        assertEquals("正文", MessageDisplay(chat, cache).entry(message, 3).text())
        chat.library.globalScripts = listOf(rule.copy(replace = "乙"))
        assertEquals("乙", second.text())
        assertNull(second.cached(frontend, second.text()))
        val display = MessageDisplay(chat, cache)
        val partial = message.copy(text = "正文未完")
        assertEquals("乙未完", display.entry(partial, 0, streaming = true).text())
        assertEquals(3, cache.regex.misses)
        assertEquals("乙未完", display.entry(partial, 0).text())
        assertEquals(4, cache.regex.misses)
    }

    @Test
    fun firstFrameReusesFormattedTextAndEditsNeverShowOldText() = runBlocking {
        val cache = RenderCache()
        var visible by mutableStateOf(true)
        var text by mutableStateOf("**正文**")
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalRenderCache provides cache) {
                if (visible) MarkdownBody(text, Modifier, ReplyMessageStyle)
            }
        }.use { scene ->
            var time = 0L
            fun frame(): List<String> {
                scene.render(time++ * 16_666_667L).close()
                return scene.texts()
            }
            for (i in 1..100) {
                val shown = frame()
                assertFalse(text in shown)
                if ("正文" in shown) break
                Thread.sleep(10)
            }
            assertEquals(listOf("正文"), frame())
            visible = false
            frame()
            visible = true
            assertEquals(listOf("正文"), frame())
            withTimeout(3000) { while (cache.markdown.hits == 0) { frame(); delay(2) } }
            assertEquals(1, cache.markdown.hits)
            text = "**新消息**"
            assertTrue(frame().none { it == "正文" || it == text })
        }
    }

    private fun ImageComposeScene.texts() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    @Test
    fun streamingReusesCompleteBlocksUntilThePrefixChanges() {
        val prefix = "山路".repeat(800) + "\n"
        val blocks = StreamBlocks(MessageBlockSize, false)
        blocks.update(prefix + "走")
        val initial = blocks.complete.single()
        blocks.update(prefix + "走到山顶")
        assertSame(initial, blocks.complete.single())
        assertEquals(prefix.length, blocks.tail)
        blocks.update("新" + prefix + "走")
        assertEquals("新" + prefix.trimEnd(), blocks.complete.single())
        blocks.update("走")
        assertTrue(blocks.complete.isEmpty())
        assertEquals(0, blocks.tail)
    }

    @Test
    fun streamingResetsAfterMarkdownBoundaryOrParagraphChanges() {
        val blocks = StreamBlocks(768, true)
        blocks.update("标题\n正文\n\n末段", 3)
        assertEquals(listOf("正文"), blocks.complete)
        val complete = blocks.complete
        blocks.update("标题\n正文\n\n末段续写", 3)
        assertSame(complete, blocks.complete)
        blocks.update("标题\n正文\n下一行", 3)
        assertTrue(blocks.complete.isEmpty())
        blocks.update("标题\n正文\n\n末段")
        assertEquals(listOf("标题\n正文"), blocks.complete)
    }

    @Test
    fun pacedBlocksMatchOnlyTheVisiblePrefixAndReuseCompletedParagraphs() {
        val first = "标题\n"
        val text = first + "短段\n\n" + "长".repeat(MessageBlockSize) + "\n\n下一段\n\n尾声"
        for (paragraphs in listOf(false, true)) {
            val blocks = StreamBlocks(MessageBlockSize, paragraphs)
            fun checkVisible(source: String, end: Int) {
                val expected = messageBlocks(source.substring(first.length, end), paragraphs)
                blocks.update(source, first.length, end)
                assertEquals(expected.dropLast(1), blocks.complete)
                assertEquals(expected.last(), source.substring(blocks.tail, end))
            }
            for (end in first.length..text.length) checkVisible(text, end)
            val completed = blocks.complete
            checkVisible(text, text.length - 1)
            assertSame(completed, blocks.complete)
            checkVisible(text.replace("短段", "改写"), text.length)
            checkVisible(text, first.length + 3)
            checkVisible(text, text.length)
        }
    }

    @Test
    fun provisionalSizesNeverReplaceMeasuredHeight() = runBlocking {
        val cache = RenderCache()
        val message = ChatMessage(1, 0, false, "正文")
        val height = MessageHeight(cache, 1, message, "layout")
        height.record(360, 360, 240)
        var pending by mutableStateOf(true)
        ImageComposeScene(360, 640) {
            if (pending) height.pendingSize()
            Spacer(Modifier.messageHeight(height, true).height(80.dp))
        }.use { scene ->
            scene.render(0).close()
            assertEquals(240, cache.heights.read(1 to 1)?.pixels)
            pending = false
            repeat(3) { scene.render((it + 1) * 16_666_667L).close() }
            assertEquals(80, cache.heights.read(1 to 1)?.pixels)
        }
    }

    @Test
    fun onlyMatchingTextAndLayoutReuseSize() = runBlocking {
        val cache = RenderCache()
        val message = ChatMessage(1, 0, false, "**原文**")
        var restored by mutableStateOf(false)
        ImageComposeScene(360, 640) {
            val original = rememberMessageHeight(cache, 1, message, message.text, ReplyMessageStyle)
            if (original.preparing) return@ImageComposeScene
            if (!restored) {
                original.record(320, 180, 120)
                original.record(320, 200, 120)
                return@ImageComposeScene
            }
            val size = assertNotNull(rememberMessageHeight(cache, 1, message, message.text, ReplyMessageStyle).get(320))
            assertEquals(200, size.width)
            assertEquals(120, size.pixels)
            assertNull(original.get(300))
            assertNull(rememberMessageHeight(cache, 1, message, "**替换后**", ReplyMessageStyle).get(320))
            assertNull(rememberMessageHeight(cache, 1, message, message.text, ReplyMessageStyle.copy(fontSize = 24.sp)).get(320))
        }.use { scene ->
            var frame = 0L
            withTimeout(3000) {
                do {
                    scene.render(frame++ * 16_666_667L).close()
                    delay(2)
                } while (cache.heights.read(1 to message.id) == null)
            }
            assertEquals(200, cache.heights.read(1 to message.id)?.width)
            restored = true
            scene.render(frame * 16_666_667L).close()
        }
    }

    @Test
    fun cardSizesSurviveRestartUntilRemeasuredAtTheSameWidth() = withDatabase { path ->
        val first = CardSize(320, 72)
        val second = CardSize(280, 120)
        val pending = CardSize(0, 8)
        repeat(2) { pass ->
            reopen(path) { state ->
                val chat = state.chats.first { it.title == "东岸来信" }
                state.open(chat)
                val message = chat.messages.last()
                val height = MessageHeight(RenderCache(state.renderStore), chat.id, message, "cards", "openui-lang")
                if (pass == 0) {
                    height.card(320, 0, pending, 8)
                    height.record(320, 320, 8)
                    assertNull(height.get(320))
                    height.card(320, 0, first, 8)
                    height.card(320, 80, second, 8)
                    height.record(320, 320, 240)
                } else {
                    assertEquals(first, height.card(320, 0, pending, 8))
                    assertEquals(second, height.card(320, 80, pending, 8))
                    val resized = CardSize(320, 96)
                    assertEquals(resized, height.card(320, 0, resized, 8))
                    height.record(320, 320, 264)
                    assertEquals(mapOf(0 to resized, 80 to second), height.get(320)?.cards)
                    assertEquals(pending, height.card(280, 0, pending, 8))
                }
            }
        }
    }

    @Test
    fun markdownSizeSurvivesRestartThroughParsingAndMeasurement() = withDatabase { path ->
        for (paragraphs in listOf(1, 3, 80)) {
            val text = if (paragraphs == 1) "**第1段**" else
                (1..paragraphs).joinToString("\n\n") { "**第${it}段**" + "山路".repeat(15) }
            var expected = IntSize.Zero
            repeat(2) { pass ->
                reopen(path) { state ->
                    val chat = state.chats.first { it.title == "东岸来信" }
                    state.open(chat)
                    if (pass == 0) assertTrue(chat.editMessage(chat.messages.last(), text))
                    val message = chat.messages.last()
                    val cache = RenderCache(state.renderStore)
                    val display = MessageDisplay(chat, cache)
                    var size = IntSize.Zero
                    ImageComposeScene(360, 640) {
                        Column(Modifier.verticalScroll(rememberScrollState()).wrapContentWidth().onSizeChanged { size = it }) {
                            MessageItem(chat, message, 0, false, rememberLazyListState(), { _, _ -> }, {}, {}, {},
                                null, display, remember { ReplyPlayback() })
                        }
                    }.use { scene ->
                        for (frame in 0..120) {
                            scene.render(frame * 16_666_667L).close()
                            if (pass == 1) assertEquals(expected, size, "段落数 $paragraphs，第 $frame 帧")
                            if (scene.texts().any { "第1段" in it }) break
                            Thread.sleep(5)
                        }
                        assertTrue(scene.texts().any { "第1段" in it })
                        if (paragraphs == 1) assertTrue(size.width in 1 until 360) else assertTrue(size.height > 100)
                        expected = size
                    }
                    if (pass == 1) {
                        assertNotNull(message.cachedHeight?.width)
                        assertEquals(0, cache.heights.misses)
                        assertTrue(chat.editMessage(message, "已修改"))
                        assertNull(chat.messages.last().cachedHeight)
                    }
                }
            }
        }
    }

    @Test
    fun streamingHandoffMeasuresVisibleParagraphsBeforeReleasingPreview() = runBlocking {
        val text = (1..60).joinToString("\n\n") { "**第${it}段** 海风轻拂码头，远处的船只正缓缓驶向岸边，人们正在等待日出。" }
        val cache = RenderCache()
        for (bottom in listOf(false, true)) {
            var preview by mutableStateOf(true)
            lateinit var scroll: androidx.compose.foundation.ScrollState
            ImageComposeScene(360, 640) {
                scroll = rememberScrollState()
                MarkdownBody(text, Modifier.verticalScroll(scroll, reverseScrolling = bottom), ReplyMessageStyle,
                    cache, behindPreview = preview, onReady = if (preview) ({ preview = false }) else null)
            }.use { scene ->
                var time = 0L
                fun frame() = scene.render(time++ * 16_666_667L).close()
                for (i in 1..120) {
                    frame()
                    if (!preview) break
                    delay(5)
                }
                assertFalse(preview)
                val visible = scene.texts()
                assertTrue(visible.any { it.startsWith(if (bottom) "第60段" else "第1段") })
                assertFalse(visible.any { it.startsWith(if (bottom) "第1段" else "第60段") })
                val height = scroll.maxValue
                repeat(5) { frame() }
                assertEquals(height, scroll.maxValue)
                scroll.scrollTo(height)
                repeat(3) { frame() }
                assertTrue(scene.texts().any { it.startsWith(if (bottom) "第1段" else "第60段") })
                assertEquals(height, scroll.maxValue)
            }
        }
    }

    @Test
    fun prelayoutKeepsThePreviewUntilAllVisibleBlocksAreMeasured() = runBlocking {
        val text = (1..20).joinToString("\n\n") { "**段落$it**\n\n> 引用$it" } + "\n\n结尾"
        for (catchUp in listOf(false, true)) {
            var preview by mutableStateOf(true)
            var pacing by mutableStateOf(true)
            ImageComposeScene(360, 640) {
                MarkdownBody(text, Modifier.verticalScroll(rememberScrollState()), ReplyMessageStyle,
                    behindPreview = preview, paceLayout = preview && pacing, onReady = if (preview) ({ preview = false }) else null)
            }.use { scene ->
                var time = 0L
                fun frame() = scene.render(time++ * 16_666_667L).close()
                withTimeout(3000) { do { frame(); delay(2) } while (scene.texts().isEmpty()) }
                assertTrue(preview)
                assertFalse("段落1" in scene.texts())
                pacing = !catchUp
                frame()
                assertEquals(!catchUp, preview)
                withTimeout(3000) { while (preview) { frame(); delay(2) } }
                assertTrue("段落1" in scene.texts())
            }
        }
    }

    @Test
    fun denseTablesUseTheVisibleWindowEvenBelowTheTextLengthLimit() = runBlocking {
        val text = (1..12).joinToString("\n\n") {
            "**第${it}段**\n\n| 地点 | 时间 |\n| --- | --- |\n| 书架${it} | 入夜 |\n\n> 夜色渐深。"
        }
        assertTrue(text.length < MessageBlockSize)
        for (bottom in listOf(false, true)) {
            val cache = RenderCache()
            var preview by mutableStateOf(true)
            lateinit var scroll: androidx.compose.foundation.ScrollState
            ImageComposeScene(360, 500) {
                scroll = rememberScrollState()
                MarkdownBody(text, Modifier.verticalScroll(scroll, reverseScrolling = bottom), ReplyMessageStyle,
                    cache, behindPreview = preview, onReady = if (preview) ({ preview = false }) else null)
            }.use { scene ->
                var time = 0L
                fun frame() = scene.render(time++ * 16_666_667L).close()
                withTimeout(3000) { while (preview) { frame(); delay(2) } }
                val first = if (bottom) "书架12" else "书架1"
                val last = if (bottom) "书架1" else "书架12"
                fun cells() = scene.texts().map { it.trim() }
                assertTrue(first in cells(), cells().toString())
                assertFalse(last in cells())
                scroll.scrollTo(scroll.maxValue)
                repeat(8) { frame() }
                assertTrue(last in cells(), cells().toString())
                scroll.scrollTo(0)
                repeat(8) { frame() }
                assertTrue(first in cells(), cells().toString())
                assertEquals(1, cache.markdownSizes.misses)
            }
        }
    }

    @Test
    fun offscreenMarkdownReleasesPreviewBeforePreloading() = runBlocking {
        val text = "**开头**" + "清风拂面".repeat(420)
        var preview by mutableStateOf(true)
        ImageComposeScene(360, 640) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(960.dp))
                MarkdownBody(text, Modifier, ReplyMessageStyle, behindPreview = preview,
                    onReady = if (preview) ({ preview = false }) else null)
            }
        }.use { scene ->
            var time = 0L
            fun frame() = scene.render(time++ * 16_666_667L).close()
            for (i in 1..120) {
                frame()
                if (!preview) break
                delay(5)
            }
            assertFalse(preview)
            assertTrue(scene.texts().isEmpty())
            repeat(5) { frame() }
            assertTrue(scene.texts().any { it.startsWith("开头") })
        }
    }

    @Test
    fun plainTextOnlyComposesTheWindowAndKeepsFullScrollExtent() = runBlocking {
        val cache = RenderCache()
        val text = (1..28).joinToString("\n") { "段落$it " + "小路".repeat(800) }
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ImageComposeScene(360, 640) {
            scroll = rememberScrollState()
            LongMessage(cache, text, Modifier.verticalScroll(scroll), ReplyMessageStyle)
        }.use { scene ->
            var time = 0L
            fun frame() = scene.render(time++ * 16_666_667L).close()
            withTimeout(5000) {
                do { frame(); delay(2) } while (scene.texts().isEmpty())
            }
            val extent = scroll.maxValue
            assertTrue(extent > 640)
            assertTrue(scene.texts().first().startsWith("段落1 "))
            for (offset in listOf(extent, extent / 2, 0)) {
                scroll.scrollTo(offset)
                repeat(3) { frame() }
                assertEquals(extent, scroll.maxValue)
                assertEquals(offset, scroll.value)
                val visible = scene.texts()
                assertTrue(visible.size in 1 until 28)
                when (offset) {
                    extent -> assertTrue(visible.last().startsWith("段落28 "))
                    0 -> assertTrue(visible.first().startsWith("段落1 "))
                    else -> assertTrue(visible.any { it.startsWith("段落14 ") || it.startsWith("段落15 ") })
                }
            }
            assertEquals(1, cache.plainSizes.misses)
        }
    }

    @Test
    fun longMessageKeepsHeightAndRendersTheScrolledWindow() = runBlocking {
        val cache = RenderCache()
        val text = (1..120).joinToString("\n\n") { "**第${it}段**" + "清风拂面".repeat(20) }
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ImageComposeScene(360, 640) {
            scroll = rememberScrollState()
            MarkdownBody(text, Modifier.verticalScroll(scroll), ReplyMessageStyle, cache)
        }.use { scene ->
            var time = 0L
            fun frame() = scene.render(time++ * 16_666_667L).close()
            for (i in 1..100) {
                frame()
                if (cache.markdownSizes.misses > 0) break
                Thread.sleep(10)
            }
            repeat(3) { frame() }
            val height = scroll.maxValue
            assertTrue(scene.texts().first().startsWith("第1段"))
            assertTrue(scene.texts().size < 120)
            scroll.scrollTo(height)
            repeat(4) { frame() }
            assertEquals(height, scroll.maxValue)
            assertTrue(scene.texts().last().startsWith("第120段"))
            assertTrue(scene.texts().size < 120)

            scroll.scrollTo(height / 2)
            repeat(3) { frame() }
            scene.constraints = Constraints(maxWidth = 355, maxHeight = 640)
            for (i in 1..100) {
                frame()
                assertEquals(height / 2, scroll.value)
                if (cache.markdownSizes.misses > 1) break
                delay(5)
            }
            repeat(3) { frame() }
            assertEquals(2, cache.markdownSizes.misses)
            assertEquals(height / 2, scroll.value)
        }
    }

    @Test
    fun headingAndTableDoNotForceSurroundingBlocksToRender() {
        checkFirstWindow("##")
        checkFirstWindow(">")
    }

    private fun checkFirstWindow(prefix: String) {
        val cache = RenderCache()
        val text = (1..250).joinToString("\n\n") {
            if (it == 127) "| 标题 |\n| --- |\n| 表格内容 |" else "$prefix 第${it}段 " + "测试内容".repeat(24)
        }
        ImageComposeScene(360, 640) {
            MarkdownBody(text, Modifier.verticalScroll(rememberScrollState()), ReplyMessageStyle, cache)
        }.use { scene ->
            var time = 0L
            for (i in 1..150) {
                scene.render(time++ * 16_666_667L).close()
                val lines = scene.texts()
                if (lines.isNotEmpty()) {
                    assertTrue(lines.size < 100, "首次排版节点数 ${lines.size}")
                    assertTrue(lines.any { "第1段" in it })
                    return
                }
                Thread.sleep(5)
            }
            fail("未显示标题")
        }
    }

    @Test
    fun plainRepliesShareLayoutAndRemeasureOnlyOnWidthChange() = runBlocking {
        val cache = RenderCache()
        val text = "长段落".repeat(900)
        ImageComposeScene(360, 640) {
            Box { repeat(2) { LongMessage(cache, text, Modifier, ReplyMessageStyle) } }
        }.use { scene ->
            var time = 0L
            suspend fun awaitBoth() = withTimeout(3000) {
                do {
                    scene.render(time++ * 16_666_667L).close()
                    delay(2)
                } while (scene.texts().count { it == text } != 2)
            }
            awaitBoth()
            assertEquals(1, cache.plainSizes.misses)
            scene.constraints = Constraints(maxWidth = 280, maxHeight = 640)
            withTimeout(3000) {
                while (cache.plainSizes.misses < 2) awaitBoth()
            }
            scene.constraints = Constraints(maxWidth = 360, maxHeight = 640)
            awaitBoth()
            assertEquals(2, cache.plainSizes.misses)
            assertTrue(cache.plainSizes.hits > 0)
        }
    }

    @Test
    fun simultaneousMessagesShareParsingAndMeasurement() {
        val cache = RenderCache()
        val text = "**重复**" + "正文".repeat(850)
        var visible by mutableStateOf(true)
        ImageComposeScene(360, 640) {
            if (visible) Box {
                repeat(15) { MarkdownBody(text, Modifier, ReplyMessageStyle, cache) }
            }
        }.use { scene ->
            for (i in 1..150) {
                scene.render(i * 16_666_667L).close()
                if (scene.texts().size == 15) break
                Thread.sleep(5)
            }
            assertEquals(15, scene.texts().size)
            visible = false
            scene.render(151 * 16_666_667L).close()
            assertTrue(scene.texts().isEmpty())
            visible = true
            scene.render(152 * 16_666_667L).close()
            assertEquals(15, scene.texts().size)
            assertEquals(1, cache.markdown.misses)
            assertEquals(1, cache.markdownSizes.misses)
        }
    }

    @Test
    fun preloadingSharesWebDetectionAndCancelledOwnerCanBeReplaced() = runBlocking {
        val cache = RenderCache()
        val display = MessageDisplay(AppState(false).current, cache)
        val frontend = readTavernFrontend()
        val text = "<div>天气</div>"
        val results = (1..6).map { index ->
            async {
                display.entry(ChatMessage(index, 0, false, text), 0).pages(frontend, text, "测试")
            }
        }.awaitAll()
        assertTrue(results.all { it === results.first() })
        assertEquals(1, cache.pages.misses)
        val stage = RenderStage<String, String>(8) { _, value -> value.length }
        val owner = launch(start = CoroutineStart.UNDISPATCHED) { stage.load("a") { awaitCancellation() } }
        val follower = async(start = CoroutineStart.UNDISPATCHED) { stage.load("a") { "已接手" } }
        owner.cancelAndJoin()
        assertEquals("已接手", withTimeout(2000) { follower.await() })
    }

    @Test
    fun displaySignatureTracksEffectiveRulesAndNames() {
        val rule = RegexScript(find = "山", replace = "{{char}}")
        val next = RegexScript(find = "水", replace = "{{user}}")
        val input = DisplayInput("山水", listOf(rule, next), Target.Reply, "阿岚", "小雨")
        val key = input.signature()
        fun changed(first: RegexScript) = input.copy(rules = listOf(first, next)).signature()
        assertEquals(key, changed(rule.copy(id = "new", name = "改名")))
        assertNotEquals(key, changed(rule.copy(replace = "海")))
        assertNotEquals(key, changed(rule.copy(find = "海")))
        assertNotEquals(key, changed(rule.copy(trim = listOf("山"))))
        assertNotEquals(key, changed(rule.copy(targets = listOf(Target.Thought.code))))
        assertNotEquals(key, changed(rule.copy(substitute = 1)))
        assertNotEquals(key, input.copy(rules = input.rules.reversed()).signature())
        assertNotEquals(key, input.copy(character = "南星").signature())
        assertNotEquals(key, input.copy(user = null).signature())
        assertNotEquals(key, input.copy(target = Target.User).signature())
        assertNotEquals(key, input.copy(text = "河").signature())
    }

    @Test
    fun identicalShortRepliesPersistSeparatelyAcrossChats() = withDatabase { path ->
        val rule = RegexScript(find = "山", replace = "**海**")
        repeat(2) { pass ->
            reopen(path) { state ->
                val cache = RenderCache(state.renderStore)
                state.library.globalScripts = listOf(rule)
                for (title in listOf("东岸来信", "末班渡船")) {
                    val chat = state.chats.first { it.title == title }
                    state.open(chat)
                    if (pass == 0) assertTrue(chat.editMessage(chat.messages.last(), "山"))
                    val message = chat.messages.last()
                    if (pass == 1) assertEquals("**海**", message.cachedDisplay?.text)
                    assertEquals("**海**", MessageDisplay(chat, cache).entry(message, 0).text())
                }
                assertEquals(if (pass == 0) 1 else 0, cache.regex.misses)
                if (pass == 0) assertEquals(1, cache.regex.hits)
                else assertEquals(2, cache.regex.diskHits)
            }
        }
    }

    @Test
    fun restoringPreviousRulesUpdatesThePersistedResult() = withDatabase { path ->
        val a = RegexScript(find = "寄信", replace = "收信")
        val b = a.copy(replace = "读信")
        repeat(3) { pass ->
            reopen(path) { state ->
                val chat = state.chats.first { it.title == "东岸来信" }
                state.open(chat)
                val cache = RenderCache(state.renderStore)
                val message = chat.messages.last()
                suspend fun show(rule: RegexScript) = withContext(Dispatchers.Main.immediate) {
                    chat.library.globalScripts = listOf(rule)
                    assertEquals(message.text.replace(rule.find, rule.replace),
                        MessageDisplay(chat, cache).entry(message, 0).text())
                }
                show(a)
                if (pass > 0) assertEquals(1, cache.regex.diskHits)
                if (pass == 1) {
                    show(b)
                    show(a)
                    assertEquals(1, cache.regex.hits)
                }
            }
        }
    }

    @Test
    fun upgradeRestartAndEditKeepCacheSeparateFromSource() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use {
            it.execSQL("DROP TABLE IF EXISTS render_cache")
            it.execSQL("PRAGMA user_version=19")
        }
        val text = "<div>山路</div>" + "风景".repeat(5000)
        val rule = RegexScript(find = "山路", replace = "小径")
        val frontend = readTavernFrontend()
        var signature = ""
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            assertTrue(chat.editMessage(chat.messages.last(), text))
            val message = chat.messages.last()
            chat.library.globalScripts = listOf(rule)
            chat.displayText(message, 0) { signature = it.signature(); it.render() }
            val display = MessageDisplay(chat, RenderCache(state.renderStore)).entry(message, 0)
            val output = display.text()
            assertEquals("<div>小径</div>", display.pages(frontend, output, "测试").single().html)
            assertTrue(state.storageUsage()!!.renders > 0)
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            val message = chat.messages.last()
            assertEquals(text, message.text)
            val saved = assertNotNull(message.cachedDisplay)
            assertEquals(signature, saved.signature)
            val output = saved.text
            assertTrue(saved.markdown)
            assertEquals(text.replace("山路", "小径"), output)
            val store = assertNotNull(state.renderStore)
            assertNotNull(store.pages(chat.id, message.id, frontend.signature(output)))
            assertNull(store.pages(chat.id, message.id, frontend.signature(text)))
            chat.library.globalScripts = listOf(rule)
            val cache = RenderCache(store)
            val restored = MessageDisplay(chat, cache).entry(message, 0)
            assertEquals(output, restored.text())
            val page = restored.pages(frontend, output, "测试").single()
            assertEquals("<div>小径</div>", page.html)
            assertEquals(frontend.signature(output), page.sourceSignature)
            for (stage in listOf(cache.regex, cache.detection, cache.pages)) {
                assertEquals(1, stage.diskHits)
                assertEquals(0, stage.misses)
            }
            assertSame(output, MessageDisplay(chat, cache).entry(message, 1).text())
            assertEquals(1, cache.regex.hits)
            assertNotNull(restored.cached(frontend, output))
            assertEquals(1, cache.pages.hits)
            assertTrue(store.clear())
            assertEquals(0L, state.storageUsage()!!.renders)
            assertNull(store.pages(chat.id, message.id, frontend.signature(output)))
            chat.library.globalScripts = listOf(rule.copy(replace = "街道"))
            val entry = MessageDisplay(chat, RenderCache(store)).entry(message, 0)
            assertTrue(entry.text().startsWith("<div>街道"))
            assertTrue(state.storageUsage()!!.renders > 0)
            assertTrue(chat.editMessage(message, "修改后"))
            assertEquals(0L, state.storageUsage()!!.renders)
        }
    }
}
