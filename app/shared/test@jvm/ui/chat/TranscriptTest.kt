package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.app.Lan
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.DiagnosticsOwner
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.chat.MessageBody
import io.github.kineks0_0.luminaweave.domain.chat.MessagePage
import io.github.kineks0_0.luminaweave.domain.chat.HistoryStart
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.asPackage
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.chat.components.message.LocalSmoothStreaming
import io.github.kineks0_0.luminaweave.ui.chat.components.message.LocalStreamingFollow
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPanel
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.settings.appearance.StreamingPreviewPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import kotlin.test.*

class TranscriptTest {
    @Test
    fun summaryMarkerDrillsIntoTheRecordedStagesAndMessageMenuOpensMemory() {
        val state = AppState(false)
        state.start(Role.Lan)
        val chat = state.current
        val start = chat.messages.single()
        val branch = chat.active
        branch.messages.addAll(listOf(ChatMessage(12, start.id, true, "交还钥匙"), ChatMessage(14, 12, false, "收到了")))
        val first = MemorySummary(1, 2, 1, null, "相遇", source = MemorySource(0..0), kind = SummaryKind.Stage)
        val second = MemorySummary(2, 3, 2, null, "归还", source = MemorySource(1..1), kind = SummaryKind.Stage)
        val merge = MemorySummary(3, 3, 2, null, "码头之约", kind = SummaryKind.Merge, dependencies = listOf(1, 2))
        branch.summaries.addAll(listOf(first, second, merge))
        chat.draft = "明天见"
        ImageComposeScene(360, 760) {
            ChatScreen(state, {}, {})
            ChatPanel(state, state.panel) { state.panel = it }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(30) { scene.render(time++ * 16_666_667L).close() }
            fun find(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .lastOrNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
            fun click(label: String) {
                assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!())
                settle()
            }
            settle()
            click(merge.label)
            click("查看来源")
            assertNotNull(find("组成阶段"))
            assertNotNull(find(first.label))
            click(second.label)
            assertNotNull(find("当前原文 · 第 2 条"))
            assertNotNull(find("第 2 条 · 我"))
            assertNotNull(find("重新压缩"))
            click("返回上级摘要")
            assertNotNull(find("组成阶段"))
            click("关闭来源")
            val long = merge.copy(version = 4, text = "东码头的雾还没有散。".repeat(40))
            branch.summaries.add(long)
            settle()
            click(long.label)
            assertNotNull(find(long.text))
            click("重新压缩")
            assertEquals(Panel.Memory, state.panel)
            assertEquals(long, state.memorySummary)
            assertNotNull(find("重建 · 阶段概述 · 第 1–2 条"))
            assertNull(find("重读 · 第 2 条"))
            click("取消")
            assertNull(find("确认重压范围"))
            state.panel = null
            settle()
            val node = generateSequence(assertNotNull(find("交还钥匙"))) { it.parent }
                .first { SemanticsActions.OnLongClick in it.config }
            assertTrue(node.config[SemanticsActions.OnLongClick].action!!())
            settle()
            click("查看关联摘要")
            assertEquals(Panel.Memory, state.panel)
            assertEquals(12, state.memoryMessage)
            assertNull(state.memorySummary)
            click("重新压缩")
            assertNotNull(find("重读 · 第 2 条"))
            assertNotNull(find("重建 · 阶段概述 · 第 1–2 条"))
            click("取消")
            assertEquals(4, branch.summaries.size)
            assertFalse(chat.inHistory)
            assertEquals("明天见", chat.draft)
        }
    }

    @Test
    fun compactComposerKeepsDraftAndHeaderActionsOnNarrowScreens() {
        val state = sampleState()
        val title = "西岸钟楼最后一位守钟人 · 阿岚"
        state.current.role = Role("harbor", title)
        val model = ChatModel("m", "s", "magnum-v4-72b", 8192, 1024,
            Thinking(manual = listOf(Effort.Auto), chat = Effort.Auto))
        state.configureModel(model.item(""), ChatService("s", "测试", "https://example.invalid", ""), model)
        ImageComposeScene(320, 640) { ChatScreen(state, {}, {}) }.use { scene ->
            var time = 0L
            fun settle() = repeat(4) { scene.render(time++ * 16_666_667L).close() }
            fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            fun labels(text: String) = nodes().filter {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
            }
            fun buttons(name: String) = nodes().filter {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true
            }

            settle()
            val menu = buttons("打开会话侧边栏").single().boundsInRoot
            val preview = buttons("提示词预览").single().boundsInRoot
            for (name in listOf(title, "Magnum V4 72b")) {
                val label = nodes().single { node ->
                    val text = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
                    !text.isNullOrEmpty() && name.startsWith(text) && node.boundsInRoot.center.y in menu.top..menu.bottom
                }
                assertTrue(label.boundsInRoot.left >= menu.right, name)
                assertTrue(label.boundsInRoot.right <= preview.left, name)
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
                assertTrue(layouts.single().getLineEnd(0, visibleEnd = true) > 0, name)
            }
            assertTrue(labels("自动").isEmpty())
            scene.constraints = Constraints(maxWidth = 720, maxHeight = 640)
            settle()
            assertTrue(labels("自动").single().boundsInRoot.right <= buttons("提示词预览").single().boundsInRoot.left)
            assertEquals(2, buttons("会话选项").size)
            assertEquals(1, labels("说点什么…").size)
            state.current.draft = "草稿"
            state.changeCompactComposer(true)
            state.changeShowComposerOptions(false)
            state.changeShowChatRole(false)
            state.changeShowChatModel(false)
            settle()
            assertTrue(labels(title).isEmpty())
            assertTrue(labels("自动").isEmpty())
            assertEquals(1, buttons("会话选项").size)
            assertEquals(48f, buttons("发送").single().boundsInRoot.width)
            assertEquals("草稿", buttons("消息输入框").single().config[SemanticsProperties.EditableText].text)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun requestDetailsOnlyExpandInDeveloperMode() {
        val state = AppState(false)
        val details = MessageExtension(0, """{"requestEffort":"high","effort":"low","thinkingMs":1250,"firstTextMs":1501,"totalMs":2000}""")
        state.current.active.messages.add(ChatMessage(1, 0, false, "回复", extensions = mapOf(DiagnosticsOwner to details)))
        state.changeDeveloperMode(true)
        val raw = """{"model":"test"}"""
        state.current.requestLog()!![state.current.id, 1] = RequestTrace(details.payload, raw, "data: first\ndata: second", "完整正文")
        var copied: String? = null
        val clipboard = object : ClipboardManager {
            override fun setText(annotatedString: AnnotatedString) { copied = annotatedString.text }
            override fun getText() = copied?.let(::AnnotatedString)
        }
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                Transcript(state.current, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(4) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun find(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text == text } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true }
            settle()

            fun click(label: String) {
                assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            click("请求详情")
            assertNotNull(find("完整正文"))
            click("概览")
            assertNotNull(find("high"))
            assertNotNull(find("low"))
            assertNotNull(find("1.25 s"))
            assertNotNull(find("1.501 s"))
            assertNotNull(find("2 s"))
            state.changeRequestTimeInMs(true)
            settle()
            assertNotNull(find("1250 ms"))
            assertNotNull(find("1501 ms"))
            assertNotNull(find("2000 ms"))
            click("原始请求")
            click("复制原文")
            assertEquals(raw, copied)
            click("输出正文")
            assertNotNull(find("完整正文"))
            assertNull(find("data: first"))
            click("复制正文")
            assertEquals("完整正文", copied)
            click("原始响应")
            click("原文")
            assertNotNull(find("data: first"))
            click("搜索当前内容")
            val search = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { SemanticsActions.SetText in it.config }
            assertTrue(search.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("second")))
            settle()
            assertNotNull(find("data: first"))
            click("复制匹配行")
            assertEquals("data: second", copied)
            click("输出正文")
            assertNotNull(find("完整正文"))
            assertNull(find("data: second"))
            state.changeDeveloperMode(false)
            settle()
            assertNull(find("请求详情"))
            assertNull(find("收起请求详情"))
            assertNull(find("data: second"))
            state.changeDeveloperMode(true)
            settle()
            click("请求详情")
            click("原始响应")
            assertNotNull(find("原始数据已清除"))
        }
    }

    @Test
    fun developerReplayStreamsOnlyTheSelectedReplyAndRestoresIt() = runBlocking {
        val state = AppState(false)
        val chat = state.current
        val reply = ChatMessage(1, 0, false, "雨停了。🌧️我们沿着石板路继续往前走。", extensions =
            mapOf(DiagnosticsOwner to MessageExtension(0, "{}")))
        val next = ChatMessage(2, 1, true, "下一条消息")
        chat.active.messages.addAll(listOf(reply, next))
        ImageComposeScene(320, 480) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Typewriter,
                LocalSmoothStreaming provides true) {
                Transcript(chat, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            fun render() {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun find(label: String) = nodes().firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
            }
            fun click(label: String) {
                assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!())
                repeat(4) { render() }
            }
            repeat(8) { render() }
            assertNull(find("回放"))
            state.changeDeveloperMode(true)
            repeat(8) { render() }
            assertTrue(assertNotNull(find("回放")).boundsInRoot.left >= assertNotNull(find("请求详情")).boundsInRoot.right)
            click("回放")
            withTimeout(2000) {
                while (nodes().none { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("雨") && it.text.endsWith("▏") } == true
                }) {
                    delay(5)
                    render()
                }
            }
            assertNull(find(reply.text))
            assertNotNull(find(next.text))
            assertSame(reply, chat.messages.first())
            assertFalse(chat.busy)
            click("停止")
            assertNotNull(find(reply.text))
            click("回放")
            withTimeout(5000) {
                while (find("停止") != null) {
                    delay(10)
                    render()
                }
            }
            assertNotNull(find(reply.text))
            assertNotNull(find("回放"))
            click("回放")
            state.changeDeveloperMode(false)
            repeat(8) { render() }
            assertNull(find("回放"))
            assertNull(find("停止"))
            assertNotNull(find(reply.text))
            assertEquals(listOf(reply, next), chat.messages)
        }
    }

    @Test
    fun sendingNextMessageKeepsVisibleReplyMounted() {
        val chat = AppState(false).current
        chat.active.messages.add(ChatMessage(1, 0, false, "网页选项"))
        var mounts = 0
        var releases = 0
        ImageComposeScene(360, 640) {
            Transcript(chat, {}, {}, {}, {}, replyContent = { message ->
                {
                    DisposableEffect(message.id) {
                        mounts++
                        onDispose { releases++ }
                    }
                    androidx.compose.material3.Text(message.text)
                }
            })
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(4) { scene.render(time++ * 16_666_667L).close() }
            settle()
            assertEquals(1, mounts)
            chat.active.messages.add(ChatMessage(2, 1, true, "选项一"))
            chat.active.awaitingFirstChunk = true
            settle()
            assertEquals(0, releases)
            assertEquals(1, mounts)
            chat.active.awaitingFirstChunk = false
            chat.active.messages.add(ChatMessage(3, 2, false, "下一条回复"))
            // 首段到达后，列表可能在下一次重组前先测量。
            Snapshot.sendApplyNotifications()
            scene.sendPointerEvent(PointerEventType.Move, Offset(180f, 320f))
            settle()
            assertEquals(0, releases)
            assertEquals(2, mounts)
        }
    }

    @Test
    fun streamingOnlyUpdatesTheLastRowAndStillAcceptsHistoryChanges() = runBlocking {
        val append = CompletableDeferred<(String) -> Unit>()
        var finish = CompletableDeferred<Unit>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                onText(if (append.isCompleted) "替换预览" else "第一段")
                append.complete(onText)
                finish.await()
                return null
            }
        }
        val state = AppState(false, client = client)
        val branch = Branch(1, listOf(ChatMessage(1, 0, false, "旧回复")))
        val other = Branch(2, listOf(ChatMessage(2, 0, false, "另一条分支")))
        val chat = state.createChat(Role.Assistant, "测试", "", listOf(branch, other))
        state.chats.add(0, chat)
        val model = ChatModel("m", "s", "model", 8192, 1024)
        state.configureModel(model.item(""), ChatService("s", "测试", "https://example.invalid", ""), model)
        chat.draft = "继续"
        chat.send(this)
        var lookups = 0
        try {
            val more = withTimeout(3000) { append.await() }
            ImageComposeScene(360, 640) {
                CompositionLocalProvider(LocalSmoothStreaming provides false, LocalStreamingAnimation provides StreamingAnimation.None) {
                    Transcript(chat, {}, {}, {}, {}, replyContent = { message ->
                        lookups++
                        if (message.text.startsWith("第一段")) {
                            check(!chat.busy)
                            ({ androidx.compose.material3.Text("卡片 · ${message.text}") })
                        } else null
                    })
                }
            }.use { scene ->
                var time = 0L
                suspend fun show(text: String) = withTimeout(3000) {
                    do {
                        scene.render(time++ * 16_666_667L).close()
                        delay(2)
                    } while (scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                        .none { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> text in line.text } == true })
                }
                show("第一段")
                val path = chat.transcriptPath
                val tree = chat.tree
                val previous = lookups
                assertTrue(previous > 0)
                more("第二段")
                show("第一段第二段")
                assertSame(path, chat.transcriptPath)
                assertSame(tree, chat.tree)
                assertEquals("第一段第二段", tree.node(path.last().id).message.text)
                assertEquals(previous, lookups)

                assertTrue(chat.saveExtension(1, "test", MessageExtension(0, "已更新")))
                assertEquals("已更新", chat.transcriptPath.first().extension("test"))
                chat.select(other)
                more("第三段")
                assertEquals("另一条分支", chat.transcriptPath.single().text)
                chat.select(branch)
                show("第一段第二段第三段")
                finish.complete(Unit)
                withTimeout(3000) { while (chat.busy) delay(2) }
                show("卡片 · 第一段第二段第三段")
                assertSame(chat.messages.last(), chat.transcriptPath.last())
                assertFalse(chat.transcriptPath.last().interrupted)

                val original = chat.messages.last()
                finish = CompletableDeferred()
                chat.regenerate(this, original, replace = true)
                withTimeout(3000) { while (chat.checkingBudget) delay(2) }
                show("替换预览")
                assertSame(original, chat.tree.node(original.id).message)
                chat.stop()
                show("卡片 · 第一段第二段第三段")
                assertSame(original, chat.messages.last())
            }
        } finally {
            finish.complete(Unit)
        }
    }

    @Test
    fun coldPageDoesNotDelayLoadedRowsOrReadBeforePreload() = runBlocking {
        checkColdPage(false)
        checkColdPage(true)
    }

    private suspend fun checkColdPage(tavern: Boolean) {
        val state = AppState(false)
        state.plugins.enableTavern(tavern)
        val chat = state.current
        val gate = CompletableDeferred<Unit>()
        val page = object : MessagePage {
            override var loaded = false
            override suspend fun preload() { gate.await(); loaded = true }
            override fun body(id: Int): MessageBody {
                check(loaded)
                return MessageBody(if (tavern) "旧消息{{setvar::地点::湖边}}" else "旧消息", emptyMap())
            }
            override fun release() = Unit
        }
        chat.active.messages.add(ChatMessage(1, 0, false, null, false, 0, page, null, null, false))
        if (tavern) chat.active.messages.add(ChatMessage(2, 1, true, "抵达{{getvar::地点}}"))
        chat.active.messages.add(ChatMessage(3, if (tavern) 2 else 1, false, "新消息"))
        ImageComposeScene(360, 640) { Transcript(chat, {}, {}, {}, {}) }.use { scene ->
            var time = 0L
            suspend fun awaitText(text: String) = withTimeout(3000) {
                do {
                    scene.render(time++ * 16_666_667L).close()
                    delay(2)
                } while (scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    .none { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> line.text == text } == true })
            }
            awaitText("新消息")
            assertFalse(page.loaded)
            if (tavern) {
                assertFalse(chat.storyReady)
                val lines = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                assertFalse(lines.any { "抵达" in it.text })
            }
            gate.complete(Unit)
            awaitText("旧消息")
            if (tavern) awaitText("抵达湖边")
        }
    }

    @Test
    fun resizingMovesTheReplyWithoutRebuildingItsContent() = runBlocking {
        val chat = AppState(false).current
        val reply = ChatMessage(1, 0, false, "沿岸的路灯渐次亮起。".repeat(300))
        chat.active.messages.add(reply)
        var lookups = 0
        ImageComposeScene(360, 640) {
            Transcript(chat, {}, {}, {}, {}, replyContent = {
                lookups++
                null
            })
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(3) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun bottom(text: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .singleOrNull { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text }
                ?.boundsInRoot?.bottom
            suspend fun awaitLayout(text: String) = withTimeout(3000) {
                while (bottom(text) == null) { settle(); delay(2) }
                settle()
            }

            awaitLayout(reply.text)
            val summary = MemorySummary(1, 1, 1, null, "抵达东岸。")
            chat.active.summaries.add(summary)
            awaitLayout(summary.label)
            val initial = lookups
            assertTrue(initial > 0)
            val end = assertNotNull(bottom(reply.text))
            for (size in listOf(560, 480, 400, 640)) {
                scene.constraints = Constraints(maxWidth = 360, maxHeight = size)
                settle()
                assertEquals(end - (640 - size), bottom(reply.text))
            }
            assertEquals(initial, lookups)

            val updated = reply.copy(text = reply.text + "晚安。")
            chat.active.messages[0] = updated
            awaitLayout(updated.text)
            assertEquals(end, bottom(updated.text))
        }
    }

    @Test
    fun longReplyMenuFollowsThePressAndStaysInTheWindow() = runBlocking {
        val chat = AppState(false).current
        chat.active.messages.add(ChatMessage(1, 0, false, "雨落在屋檐上。".repeat(200)))
        val presses = listOf(360 to Offset(180f, 320f), 360 to Offset(120f, 200f),
            216 to Offset(40f, 220f), 360 to Offset(320f, 550f))
        for ((width, point) in presses) {
            val middle = Offset(width / 2f, 320f)
            // 后台加载的通知和长按手势都回到渲染场景所在的线程。
            ImageComposeScene(width, 640, coroutineContext = coroutineContext) { Transcript(chat, {}, {}, {}, {}) }.use { scene ->
                var frame = 0L
                fun settle() = repeat(24) { scene.render(frame++ * 16_666_667L).close() }
                withTimeout(3000) {
                    do {
                        scene.render(frame++ * 16_666_667L).close()
                        delay(2)
                    } while (scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                        .none { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> line.text == chat.messages.last().text } == true })
                }
                settle()
                scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
                withTimeout(3000) {
                    while (scene.semanticsOwners.size == 1) {
                        delay(16)
                        scene.render(frame++ * 16_666_667L).close()
                    }
                }
                settle()
                scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
                settle()
                val menu = scene.semanticsOwners.last().getAllSemanticsNodes(mergingEnabled = true)
                    .single { SemanticsProperties.VerticalScrollAxisRange in it.config }
                val bounds = menu.boundsInWindow
                assertTrue(bounds.contains(point), "point=$point, menu=$bounds")
                if (point == middle) assertEquals(middle, Offset(bounds.left + menu.size.width / 2, bounds.top + menu.size.height / 2))
                else assertTrue((bounds.center - middle).getDistance() < (point - middle).getDistance())
                assertEquals(menu.size.width.toFloat(), bounds.width)
                assertEquals(menu.size.height.toFloat(), bounds.height)
                assertTrue(bounds.left >= 32 && bounds.right <= width - 32 && bounds.bottom <= 640)
                val outside = Offset(if (point.x < middle.x) 16f else width - 16f, bounds.center.y)
                scene.sendPointerEvent(PointerEventType.Press, outside, type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Release, outside, type = PointerType.Touch)
                settle()
                assertEquals(1, scene.semanticsOwners.size)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun messageMenuCopiesDisplayTextAndDiffersForUserAndReply() = runBlocking {
        val state = AppState(false)
        val chat = state.current
        chat.library.globalScripts = listOf(
            RegexScript(
                name = "显示替换",
                find = "原始",
                replace = "渲染后",
                targets = listOf(Target.User.code, Target.Reply.code),
                markdownOnly = true
            )
        )
        val user = ChatMessage(1, 0, fromUser = true, text = "原始用户输入")
        val reply = ChatMessage(2, 1, fromUser = false, text = "原始回复内容")
        chat.active.messages.addAll(listOf(user, reply))

        var copied: String? = null
        val clipboard = object : ClipboardManager {
            override fun setText(annotatedString: AnnotatedString) {
                copied = annotatedString.text
            }
            override fun getText(): AnnotatedString? = copied?.let(::AnnotatedString)
        }
        var regenerated: ChatMessage? = null

        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalClipboardManager provides clipboard, LocalArtState provides state) {
                Transcript(chat, {}, { regenerated = it }, {}, {})
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(ready: () -> Boolean = { true }) = withTimeout(3000) {
                fun frame() {
                    scene.render(time).close()
                    time += 16_666_667L
                }
                repeat(24) { frame() }
                while (!ready()) {
                    delay(2)
                    frame()
                }
            }
            fun allNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun findText(label: String) = allNodes().singleOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { item -> item.text == label } == true
            }
            fun nodeWithText(label: String) = assertNotNull(findText(label))
            fun longClick(label: String) {
                val target = generateSequence(nodeWithText(label)) { it.parent }
                    .first { SemanticsActions.OnLongClick in it.config }
                assertTrue(target.config[SemanticsActions.OnLongClick].action!!())
            }
            fun menuLabels() = allNodes().mapNotNull { node ->
                if (node.config.getOrNull(SemanticsProperties.Role) != androidx.compose.ui.semantics.Role.Button) return@mapNotNull null
                node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
            }

            settle { findText("渲染后回复内容") != null && findText("渲染后用户输入") != null }
            longClick("渲染后回复内容")
            settle()
            assertEquals(listOf("复制", "编辑", "重新生成", "在新分支生成", "回到这里", "查看分支", "查看关联摘要", "删除"), menuLabels())
            assertTrue(nodeWithText("复制").config[SemanticsActions.OnClick].action!!())
            settle { copied != null }
            assertEquals("渲染后回复内容", copied)

            longClick("渲染后用户输入")
            settle()
            assertEquals(listOf("复制", "编辑", "编辑后重发", "在新分支生成", "回到这里", "查看分支", "查看关联摘要", "删除"), menuLabels())
            assertTrue(nodeWithText("复制").config[SemanticsActions.OnClick].action!!())
            settle { copied != "渲染后回复内容" }
            assertEquals("渲染后用户输入", copied)

            longClick("渲染后用户输入")
            settle()
            assertTrue(nodeWithText("在新分支生成").config[SemanticsActions.OnClick].action!!())
            settle()
            assertEquals(user.id, regenerated?.id)

            state.plugins.installed.add(IllustrationPlugin.asPackage().copy(enabled = true))
            longClick("渲染后回复内容")
            settle()
            fun click(label: String) = assertTrue(nodeWithText(label).config[SemanticsActions.OnClick].action!!())
            click("更多操作")
            settle()
            assertEquals(listOf("更多操作", "生成插图", "查看关联摘要"), menuLabels())
            click("更多操作")
            settle()
            click("删除")
            settle()
            nodeWithText("删除消息？")
            click("取消")
            settle()
            assertEquals(reply, chat.messages.last())

            longClick("渲染后用户输入")
            settle()
            click("删除")
            settle()
            val single = nodeWithText("仅删除此条")
            assertTrue(single.config[SemanticsProperties.Selected])
            click("删除此条及之后的 1 条消息")
            settle()
            click("删除")
            settle { chat.messages.isEmpty() }
        }
    }

    @Test
    fun rewindToEditFromMenuAppendsRawTextAndFocusesComposer() {
        val state = AppState(false)
        state.start(Role.Lan)
        val chat = state.current
        chat.library.globalScripts = listOf(
            RegexScript(
                name = "隐藏标记",
                find = "原始",
                replace = "显示",
                targets = listOf(Target.User.code),
                markdownOnly = true
            )
        )
        val opening = chat.messages.single()
        val user = ChatMessage(2, opening.id, fromUser = true, text = "原始输入")
        val reply = ChatMessage(3, user.id, fromUser = false, text = "好的。")
        chat.active.messages.addAll(listOf(user, reply))
        chat.draft = "已有草稿"

        ImageComposeScene(360, 640) {
            ChatScreen(state, {}, {})
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun allNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun nodeWithText(label: String) = allNodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { item -> item.text == label } == true
            }
            fun composer() = allNodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("消息输入框")
            }.config

            fun longClick(label: String) {
                val target = generateSequence(nodeWithText(label)) { it.parent }
                    .first { SemanticsActions.OnLongClick in it.config }
                assertTrue(target.config[SemanticsActions.OnLongClick].action!!())
            }

            settle()
            assertFalse(composer().getOrNull(SemanticsProperties.Focused) == true)
            longClick("显示输入")
            settle()
            assertTrue(nodeWithText("编辑后重发").config[SemanticsActions.OnClick].action!!())
            settle()

            assertTrue(chat.inHistory)
            assertEquals(listOf(opening.id), chat.messages.map { it.id })
            assertEquals("已有草稿\n原始输入", chat.draft)
            val input = composer()
            assertEquals(true, input.getOrNull(SemanticsProperties.Focused))
            assertEquals("已有草稿\n原始输入", input.getOrNull(SemanticsProperties.EditableText)?.text)
            assertEquals(TextRange(chat.draft.length), input.getOrNull(SemanticsProperties.TextSelectionRange))
        }
    }

    @Test
    fun rewindToEditOnFirstUserMessageWithoutOpeningShowsEmptyPlaceholderAndFocusesComposer() {
        val state = sampleState()
        val chat = state.chats.first { it.title == "周末计划" }
        runBlocking { state.open(chat) }

        ImageComposeScene(360, 640) {
            ChatScreen(state, {}, {})
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun allNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun nodeWithText(label: String) = allNodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { item -> item.text == label } == true
            }
            fun composer() = allNodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("消息输入框")
            }.config

            fun longClick(label: String) {
                val target = generateSequence(nodeWithText(label)) { it.parent }
                    .first { SemanticsActions.OnLongClick in it.config }
                assertTrue(target.config[SemanticsActions.OnLongClick].action!!())
            }

            settle()
            longClick("周末去哪儿？")
            settle()
            assertTrue(nodeWithText("编辑后重发").config[SemanticsActions.OnClick].action!!())
            settle()

            assertTrue(chat.inHistory)
            assertEquals(HistoryStart, chat.historyPosition)
            assertTrue(chat.messages.isEmpty())
            assertEquals("周末去哪儿？", chat.draft)
            assertNotNull(nodeWithText("今天想聊点什么？"))
            assertNotNull(nodeWithText("发送将新建分支"))
            val input = composer()
            assertEquals(true, input.getOrNull(SemanticsProperties.Focused))
            assertEquals("周末去哪儿？", input.getOrNull(SemanticsProperties.EditableText)?.text)
            assertEquals(TextRange(chat.draft.length), input.getOrNull(SemanticsProperties.TextSelectionRange))
        }
    }


    @Test
    fun allStreamingAnimationStylesRenderAndFlushFullText() = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        for (style in StreamingAnimation.entries) {
            val sent = CompletableDeferred<Unit>()
            val emitReasoning = CompletableDeferred<Unit>()
            val emitReply = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val fullReply = "第一句。第二句。第三句。"
            val client = object : ChatClient {
                override suspend fun models(service: ChatService) = emptyList<ListedModel>()
                override suspend fun stream(
                    service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                    onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
                ): Int? {
                    onSent()
                    sent.complete(Unit)
                    emitReasoning.await()
                    onReasoning?.invoke("正在推理的步骤。")
                    emitReply.await()
                    onText(fullReply)
                    finish.await()
                    return null
                }
            }
            val state = AppState(false, client = client)
            state.configureModel(model.item(""), service, model)
            state.changeStreamingAnimation(style)
            val chat = state.current
            ImageComposeScene(360, 640) {
                CompositionLocalProvider(LocalStreamingAnimation provides state.streamingAnimation) {
                    Transcript(chat, {}, {}, {}, {}, collapseReasoning = false)
                }
            }.use { scene ->
                var time = 0L
                suspend fun settle(frames: Int = 8) {
                    repeat(frames) {
                        scene.render(time).close()
                        time += 16_666_667L
                        delay(2)
                    }
                }
                fun allTexts(merging: Boolean = false) = scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = merging) }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }

                chat.draft = "测试 $style"
                chat.send(this)
                withTimeout(3000) { sent.await() }
                settle()
                assertTrue(chat.active.awaitingFirstChunk)
                if (style == StreamingAnimation.None) {
                    assertTrue(allTexts().any { it == "●" }, "expected static indicator for $style")
                }

                emitReasoning.complete(Unit)
                withTimeout(3000) { while (chat.pendingReasoning.isEmpty()) delay(2) }
                settle()
                assertTrue(allTexts(merging = true).any { it == "正在思考…" }, "expected thinking header for $style")
                val cursor = if (style == StreamingAnimation.Typewriter) "▏" else "●"
                assertTrue("正在推理的步骤。$cursor" in allTexts(), "expected reasoning cursor for $style")

                emitReply.complete(Unit)
                withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
                settle(24)
                assertTrue(allTexts().any { "第一句" in it }, "expected streaming reply text for $style")

                finish.complete(Unit)
                withTimeout(3000) { while (chat.busy) delay(2) }
                if (style == StreamingAnimation.Blur) {
                    settle(4)
                    assertEquals(fullReply, chat.messages.last().text)
                    assertTrue(fullReply + cursor in allTexts(), "生成结束时保留仍在渐显的正文")
                }
                settle(8)
                assertTrue(allTexts().any { it == fullReply }, "expected exact flushed reply for $style, got ${allTexts()}")
            }
        }
    }

    @Test
    fun scrollAwayStopsAutoFollowShowsJumpButtonAndRestoresOnReturn() {
        for (mode in StreamingFollow.entries) verifyFollow(mode)
    }

    private fun verifyFollow(mode: StreamingFollow) = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        val sent = CompletableDeferred<Unit>()
        val firstChunk = CompletableDeferred<Unit>()
        val moreChunk = CompletableDeferred<Unit>()
        val tailChunk = CompletableDeferred<Unit>()
        val append = CompletableDeferred<(String) -> Unit>()
        val finish = CompletableDeferred<Unit>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                sent.complete(Unit)
                firstChunk.await()
                onText("首段回复内容。\n")
                moreChunk.await()
                onText("中段新增内容。\n".repeat(8))
                tailChunk.await()
                onText("继续输出。\n尾段自动跟随标记。")
                append.complete(onText)
                finish.await()
                return null
            }
        }
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = state.current
        for (i in 1..24) {
            chat.active.messages.add(ChatMessage(i, i - 1, i % 2 == 1, "历史消息 $i：沿岸路灯渐次亮起。"))
        }
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalStreamingFollow provides state.streamingFollow) {
                Transcript(chat, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(frames: Int = 8) {
                repeat(frames) {
                    scene.render(time).close()
                    time += 16_666_667L
                    delay(2)
                }
            }
            fun mergedNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun jumpButton() = mergedNodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("回到底部")
            }
            fun nodeContaining(text: String) = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { s -> text in s.text } == true }
            fun wheel(deltaY: Float) {
                scene.sendPointerEvent(
                    PointerEventType.Scroll,
                    Offset(180f, 320f),
                    scrollDelta = Offset(0f, deltaY)
                )
            }

            settle()
            chat.draft = "新问题"
            chat.send(this)
            withTimeout(3000) { sent.await() }
            settle()
            assertNull(jumpButton())

            wheel(-6f)
            settle()
            val anchorText = "历史消息 20"
            val anchorBefore = assertNotNull(nodeContaining(anchorText)).positionInRoot.y
            assertNotNull(jumpButton(), "expected jump-to-bottom button after scrolling away")

            state.changeStreamingFollow(mode)
            firstChunk.complete(Unit)
            withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle()
            moreChunk.complete(Unit)
            withTimeout(3000) { while ("中段新增内容" !in chat.messages.last().text) delay(2) }
            settle()
            assertNotNull(jumpButton(), "expected auto-follow to stay paused while scrolled away")
            val anchorAfter = assertNotNull(nodeContaining(anchorText)).positionInRoot.y
            assertTrue(kotlin.math.abs(anchorAfter - anchorBefore) <= 2f, "anchor drifted from $anchorBefore to $anchorAfter")

            assertTrue(assertNotNull(jumpButton()).config[SemanticsActions.OnClick].action!!())
            settle(40)
            assertNull(jumpButton(), "expected jump-to-bottom button to hide after jumping back")
            assertNotNull(nodeContaining("中段新增内容"))

            wheel(-6f)
            settle()
            assertNotNull(jumpButton())
            wheel(16f)
            settle(16)
            assertNull(jumpButton(), "expected scrolling back to bottom to restore auto-follow")

            val bottom = assertNotNull(nodeContaining("中段新增内容")).boundsInRoot.bottom
            tailChunk.complete(Unit)
            withTimeout(3000) { while ("尾段自动跟随标记" !in chat.messages.last().text) delay(2) }
            val positions = List(if (mode == StreamingFollow.Height) 46 else 12) {
                settle(1)
                assertNotNull(nodeContaining("尾段自动跟随标记")).positionInRoot.y
            }
            assertTrue(positions.distinct().size > 2 && positions.zipWithNext().all { (a, b) -> a >= b }, "$positions")
            assertEquals(bottom, assertNotNull(nodeContaining("尾段自动跟随标记")).boundsInRoot.bottom, 1f)
            assertNull(jumpButton())

            // 突发换行后遇到慢帧，随后继续追加，滚动应分帧追上最新底边。
            val emit = append.await()
            fun replyTop() = assertNotNull(nodeContaining("尾段自动跟随标记")).positionInRoot.y
            val start = replyTop()
            val steps = List(if (mode == StreamingFollow.Height) 52 else 24) { frame ->
                if (frame == 0 || frame == 5) emit("\n六行一批".repeat(6))
                if (frame == 3) time += 120_000_000L
                settle(1)
                start - replyTop()
            }
            assertTrue(steps.last() > 0 && steps.zipWithNext().all { (a, b) -> b - a in 0f..steps.last() / 4 }, "$steps")
            assertEquals(bottom, assertNotNull(nodeContaining("尾段自动跟随标记")).boundsInRoot.bottom, 1f)

            finish.complete(Unit)
            withTimeout(3000) { while (chat.busy) delay(2) }
            settle()
        }
    }

    @Test
    fun finishingMarkdownKeepsReadingPosition() = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        val finish = CompletableDeferred<Unit>()
        val initialLines = (1..170).joinToString("\n\n") { "**第 $it 行**：沿岸路灯渐次亮起。" }
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                onText(initialLines)
                finish.await()
                return null
            }
        }
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = state.current
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Fade) {
                Transcript(chat, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(frames: Int = 10) {
                repeat(frames) {
                    scene.render(time).close()
                    time += 16_666_667L
                    delay(2)
                }
            }
            fun firstVisible() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                .filter { !it.boundsInRoot.isEmpty }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .firstOrNull()?.text
            chat.draft = "长回复"
            chat.send(this)
            withTimeout(5000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle(32)
            val bottom = firstVisible()
            repeat(6) {
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(180f, 320f), scrollDelta = Offset(0f, -15f))
                settle(6)
            }
            settle(20)
            val reading = assertNotNull(firstVisible())
            assertTrue(reading.startsWith("第 ") && reading != bottom)
            finish.complete(Unit)
            withTimeout(5000) { while (chat.busy) delay(2) }
            repeat(70) {
                settle(1)
                assertEquals(reading, firstVisible(), "完成后的第 $it 帧")
            }
        }
    }

    @Test
    fun longStreamingReplyKeepsReadingPositionWhenScrolledMidReply() = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        val moreChunk = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val initialLines = (1..55).joinToString("\n") { "第 $it 行：沿岸路灯渐次亮起。" }
        val extraLines = "\n" + (56..72).joinToString("\n") { "第 $it 行：新追加的流式长句。" }
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                onText(initialLines)
                moreChunk.await()
                onText(extraLines)
                finish.await()
                return null
            }
        }
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = state.current
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Fade) {
                Transcript(chat, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(frames: Int = 10) {
                repeat(frames) {
                    scene.render(time).close()
                    time += 16_666_667L
                    delay(2)
                }
            }
            fun streamingNode() = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .first { it.config.getOrNull(SemanticsProperties.Text)?.any { s -> "第 1 行" in s.text } == true }

            chat.draft = "长回复"
            chat.send(this)
            withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle()

            fun touch(type: PointerEventType, y: Float) =
                scene.sendPointerEvent(type, Offset(180f, y), timeMillis = time / 1_000_000, type = PointerType.Touch)
            val atBottom = streamingNode().positionInRoot.y
            touch(PointerEventType.Press, 120f)
            settle(1)
            touch(PointerEventType.Move, 340f)
            settle(1)
            touch(PointerEventType.Move, 440f)
            settle()
            val topBefore = streamingNode().positionInRoot.y
            assertTrue(topBefore > atBottom)

            moreChunk.complete(Unit)
            withTimeout(3000) { while ("第 72 行" !in chat.messages.last().text) delay(2) }
            repeat(10) { frame ->
                settle(1)
                assertEquals(topBefore, streamingNode().positionInRoot.y, 1f, "reply shifted on frame $frame")
            }
            val blocks = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }.filter { it.startsWith("第 ") }
            assertTrue(blocks.size > 1)
            assertEquals(initialLines + extraLines, blocks.joinToString("\n").removeSuffix("●"))
            touch(PointerEventType.Release, 440f)
            settle()

            val jump = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .first { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("回到底部") }
            val from = streamingNode().positionInRoot.y
            assertTrue(jump.config[SemanticsActions.OnClick].action!!())
            settle(5)
            val during = streamingNode().positionInRoot.y
            settle(24)
            assertTrue(from > during && during > streamingNode().positionInRoot.y)

            finish.complete(Unit)
            withTimeout(3000) { while (chat.busy) delay(2) }
            settle()
        }
    }

    @Test
    fun streamingReasoningToggleStickyHeaderAndAutoCollapseOnReply() = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        var turn = 0
        val turn1Reasoning = CompletableDeferred<Unit>()
        val moreReasoning = CompletableDeferred<Unit>()
        val turn1Reply = CompletableDeferred<Unit>()
        val turn1Finish = CompletableDeferred<Unit>()
        val turn2Reasoning = CompletableDeferred<Unit>()
        val turn2Reply = CompletableDeferred<Unit>()
        val turn2Extra = CompletableDeferred<Unit>()
        val turn2Finish = CompletableDeferred<Unit>()
        val longThought = (1..45).joinToString("\n") { "深度推理第 $it 步，检查上下文细节。" }
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                if (++turn == 1) {
                    turn1Reasoning.await()
                    onReasoning?.invoke(longThought)
                    moreReasoning.await()
                    onReasoning?.invoke("\n再检查一行。\n下一步。")
                    turn1Reply.await()
                    onText("第一答。")
                    turn1Finish.await()
                } else {
                    turn2Reasoning.await()
                    onReasoning?.invoke("第二轮思考细节。")
                    turn2Reply.await()
                    onText("第二答。")
                    turn2Extra.await()
                    onText("补充内容。")
                    turn2Finish.await()
                }
                return null
            }
        }
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = state.current
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalStreamingAnimation provides StreamingAnimation.Fade) {
                Transcript(chat, {}, {}, {}, {},
                    collapseReasoning = state.collapseReasoning, hideCompletedReasoning = state.hideCompletedReasoning)
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(frames: Int = 8) {
                repeat(frames) {
                    scene.render(time).close()
                    time += 16_666_667L
                    delay(2)
                }
            }
            fun mergedNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun thinkingHeaders() = mergedNodes().filter {
                it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text == "正在思考…" } == true &&
                    SemanticsActions.OnClick in it.config
            }
            fun bodyVisible(text: String) = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .any { it.config.getOrNull(SemanticsProperties.Text)?.any { s -> text in s.text } == true }

            // 第一轮：长思考吸顶折叠后，首段正文到达保持折叠不闪烁
            state.changeCollapseReasoning(false)
            chat.draft = "第一问"
            chat.send(this)
            withTimeout(3000) { while (!chat.active.awaitingFirstChunk) delay(2) }
            turn1Reasoning.complete(Unit)
            withTimeout(3000) { while (chat.pendingReasoning.isEmpty()) delay(2) }
            settle()
            assertTrue(bodyVisible("深度推理第 1 步"))

            scene.sendPointerEvent(
                PointerEventType.Scroll,
                Offset(180f, 320f),
                scrollDelta = Offset(0f, -6f)
            )
            settle()
            // 只比较可见的思考正文，排除吸顶标题与回底按钮的动效。
            fun readingFrame() = scene.render(time).use { image ->
                time += 16_666_667L
                Bitmap().use { region ->
                    region.allocN32Pixels(320, 320)
                    assertTrue(image.readPixels(region, 20, 120))
                    assertNotNull(region.readPixels())
                }
            }
            val before = readingFrame()
            moreReasoning.complete(Unit)
            withTimeout(3000) { while (!chat.pendingReasoning.endsWith("下一步。")) delay(2) }
            repeat(6) { frame ->
                assertContentEquals(before, readingFrame(), "reasoning shifted on frame $frame")
                delay(2)
            }
            val sticky = thinkingHeaders().firstOrNull { it.positionInRoot.y in 0f..2f }
            assertNotNull(sticky, "expected sticky thinking header when scrolled mid-reasoning")
            assertTrue(sticky.boundsInRoot.left > 0f && sticky.boundsInRoot.right < 360f)
            assertEquals(1, thinkingHeaders().size)
            val outside = Offset(310f, sticky.boundsInRoot.center.y)
            scene.sendPointerEvent(PointerEventType.Press, outside, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, outside, type = PointerType.Touch)
            settle()
            assertTrue(bodyVisible("深度推理第 1 步"))
            assertTrue(thinkingHeaders().single().config[SemanticsActions.OnClick].action!!())
            settle(24)
            assertFalse(bodyVisible("深度推理第 1 步"))
            assertTrue(thinkingHeaders().none { it.positionInRoot.y in 0f..2f })

            turn1Reply.complete(Unit)
            withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle(2)
            assertFalse(bodyVisible("深度推理第 1 步"), "manually collapsed reasoning should stay collapsed on first chunk")
            settle(24)
            assertFalse(bodyVisible("深度推理第 1 步"))
            turn1Finish.complete(Unit)
            withTimeout(3000) { while (chat.busy) delay(2) }
            settle()

            // 第二轮：默认折叠后手动展开，首段正文自动收起，之后可手动再展开并保持
            state.changeCollapseReasoning(true)
            state.changeHideCompletedReasoning(true)
            chat.draft = "第二问\n".repeat(45)
            chat.send(this)
            withTimeout(3000) { while (!chat.active.awaitingFirstChunk) delay(2) }
            settle(30)
            turn2Reasoning.complete(Unit)
            withTimeout(3000) { while (chat.pendingReasoning.isEmpty()) delay(2) }
            settle(3)
            assertFalse(bodyVisible("第二轮思考细节。"))
            val title = thinkingHeaders().single().boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, title, type = PointerType.Touch)
            settle(5)
            scene.sendPointerEvent(PointerEventType.Release, title, type = PointerType.Touch)
            settle(24)
            assertTrue(bodyVisible("第二轮思考细节。"))

            turn2Reply.complete(Unit)
            withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle(24)
            assertFalse(bodyVisible("第二轮思考细节。"), "expanded reasoning should auto-collapse on first chunk")

            assertTrue(mergedNodes().filter {
                it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text.startsWith("已思考") } == true &&
                    SemanticsActions.OnClick in it.config
            }.maxBy { it.positionInRoot.y }.config[SemanticsActions.OnClick].action!!())
            settle(24)
            assertTrue(bodyVisible("第二轮思考细节。"))

            turn2Extra.complete(Unit)
            withTimeout(3000) { while ("补充内容" !in chat.messages.last().text) delay(2) }
            settle()
            assertTrue(bodyVisible("第二轮思考细节。"))

            turn2Finish.complete(Unit)
            withTimeout(3000) { while (chat.busy) delay(2) }
            settle()
            assertFalse(bodyVisible("已思考"))
            assertFalse(bodyVisible("第二轮思考细节。"))
            state.changeHideCompletedReasoning(false)
            settle()
            assertTrue(bodyVisible("已思考"))
        }
    }

    @Test
    fun streamingPreviewPageSwitchesStyleAndReplaysPhases() = runBlocking {
        val state = AppState(false)
        state.changeSmoothStreaming(false)
        ImageComposeScene(390, 760) {
            StreamingPreviewPage(state) {}
        }.use { scene ->
            var time = 0L
            suspend fun advance(frames: Int, stepMs: Long = 100L) {
                repeat(frames) {
                    scene.render(time).close()
                    time += stepMs * 1_000_000L
                    delay(10)
                }
            }
            fun mergedNodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun allTexts() = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }

            advance(2, 16L)
            assertTrue(mergedNodes().first {
                it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text == StreamingAnimation.Typewriter.label } == true &&
                    SemanticsActions.OnClick in it.config
            }.config[SemanticsActions.OnClick].action!!())
            assertEquals(StreamingAnimation.Typewriter, state.streamingAnimation)
            assertTrue(mergedNodes().first {
                it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text == "平滑输出" } == true &&
                    SemanticsActions.OnClick in it.config
            }.config[SemanticsActions.OnClick].action!!())
            assertTrue(state.smoothStreaming)

            withTimeout(4000) {
                while (allTexts().none { "正在思考…" in it }) advance(1, 120L)
            }
            withTimeout(5000) {
                while (allTexts().none { "夜风穿过长廊" in it }) advance(1, 120L)
            }
        }
    }

    @Test
    fun smoothStreamingPacesBurstTextAndFlushesOnFinish() = runBlocking {
        val service = ChatService("s", "测试", "https://example.invalid", "")
        val model = ChatModel("m", "s", "model", 8192, 1024, Thinking(manual = listOf(Effort.Auto)))
        val finish = CompletableDeferred<Unit>()
        val burst = "沿岸路灯渐次亮起，夜风拂过石桥，河面映出细碎微光，行人缓缓停步。"
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                onText(burst)
                finish.await()
                return null
            }
        }
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        state.changeStreamingAnimation(StreamingAnimation.Typewriter)
        state.changeSmoothStreaming(true)
        val chat = state.current
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(
                LocalStreamingAnimation provides state.streamingAnimation,
                LocalSmoothStreaming provides state.smoothStreaming
            ) {
                Transcript(chat, {}, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L
            suspend fun settle(frames: Int) {
                repeat(frames) {
                    scene.render(time).close()
                    time += 16_666_667L
                    delay(2)
                }
            }
            fun allTexts() = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }

            chat.draft = "突发分片"
            chat.send(this)
            withTimeout(3000) { while (chat.active.awaitingFirstChunk) delay(2) }
            settle(2)
            assertTrue(allTexts().none { burst in it }, "expected smooth streaming to pace burst instead of dumping immediately")

            settle(45)
            assertTrue(allTexts().any { "沿岸路灯" in it }, "expected paced text to advance over frames")

            finish.complete(Unit)
            withTimeout(3000) { while (chat.busy) delay(2) }
            settle(8)
            assertTrue(allTexts().any { it == burst }, "expected full text after finish")
        }
    }
}
