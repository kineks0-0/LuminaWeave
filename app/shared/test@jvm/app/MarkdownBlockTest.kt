package io.github.kineks0_0.luminaweave.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPrompts
import io.github.kineks0_0.luminaweave.data.local.conversation.history
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.domain.plugin.ChatFeatures
import io.github.kineks0_0.luminaweave.domain.plugin.OpenUILevel
import io.github.kineks0_0.luminaweave.domain.plugin.openUILevel
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import io.github.kineks0_0.luminaweave.sdk.LocalBlockDiagnostics
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalMessageBlocks
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageBlocks
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.chat.components.StreamingReplyText
import io.github.kineks0_0.luminaweave.ui.chat.components.TavernMessage
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageDisplay
import io.github.kineks0_0.luminaweave.domain.regex.HtmlSlot
import io.github.kineks0_0.luminaweave.domain.plugin.TavernPage
import io.github.kineks0_0.luminaweave.ui.components.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.components.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import io.github.kineks0_0.luminaweave.ui.components.rememberMessageHeight
import io.github.kineks0_0.luminaweave.ui.components.messageViewport
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import io.github.kineks0_0.luminaweave.ui.theme.ReplyMessageStyle
import kotlinx.serialization.json.*
import kotlin.test.*

class MarkdownBlockTest {
    private object Card : MarkdownBlockPlugin {
        override val id = "cards"
        override val name = "卡片"
        override val language = "openui-lang"
        override val instruction = "生成卡片"

        @Composable
        override fun Render(
            source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
            choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
        ) {}
    }

    private val reply = ChatMessage(1, 0, false, "前文\n```openui-lang\nroot = Text(\"药水\")\n```\n后文")
    private val data = """{"formState":{"count":3},"context":{"item":"药水"}}"""
    private var features by mutableStateOf(ChatFeatures(markdown = Card, uiLevel = OpenUILevel.Always))

    private fun conversation(store: ChatStore? = null, client: ChatClient = ChatCompletions) = Conversation(
        1, Role.Assistant, "商店", "", listOf(Branch(1, listOf(reply, ChatMessage(2, 1, true, "离开")))),
        1, store, client, LibraryData().apply { seed() }, MessageEvents(), requestLog = { log }, features = { features }
    )

    @Test fun inlineCardsShareSegmentKeysAndOnlyClosedFinalCardsCanWrite() = runBlocking {
        val actions = mutableMapOf<String, () -> Unit>()
        val values = mutableMapOf<String, String?>()
        val plugin = object : MarkdownBlockPlugin by Card {
            @Composable
            override fun Render(
                source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
                choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
            ) {
                Text(source)
                SideEffect {
                    actions[source] = { save(source); choose(source, null) }
                    values[source] = saved
                }
            }
        }
        features = features.copy(markdown = plugin)
        val chat = conversation()
        val html = "<div>网页</div>"
        val first = "```openui-lang\n左侧\n```"
        val last = "```openui-lang\n右侧"
        val raw = "$first\n$html\n$last"
        val at = raw.indexOf(html)
        val page = TavernPage(at until at + html.length, html)
        val prefix = blockPrefix(chat.active.id) + "cards:"
        val original = reply.copy(text = raw, extensions = mapOf(
            "${prefix}0:0" to MessageExtension(0, "甲"), "${prefix}1:0" to MessageExtension(0, "乙")
        ))
        chat.active.messages[0] = original
        var preview by mutableStateOf(true)
        var message by mutableStateOf(original)
        ImageComposeScene(360, 780) {
            val blocks = remember(message) {
                MessageBlocks(chat, chat.active, message, plugin, mutableStateOf(false))
            }
            CompositionLocalProvider(LocalMessageBlocks provides blocks) {
                if (preview) StreamingReplyText(message.text.replace(html, HtmlSlot.toString()), message.id)
                else TavernMessage(MessageDisplay.Prepared(message.text, listOf(page)), message, "测试", null, Modifier) { false }
            }
        }.use { scene ->
            var frame = 0L
            suspend fun awaitCards() {
                actions.clear()
                withTimeout(3000) {
                    while ("左侧" !in actions || "右侧" !in actions) {
                        scene.render(frame++ * 16_666_667L).close()
                        delay(2)
                    }
                }
                assertEquals("甲", values["左侧"])
                assertEquals("乙", values["右侧"])
            }
            awaitCards()
            actions.getValue("左侧")()
            actions.getValue("右侧")()
            assertEquals("", chat.draft)
            assertEquals(original.extensions, chat.messages.first().extensions)
            val previewAction = actions.getValue("左侧")
            preview = false
            awaitCards()
            previewAction()
            actions.getValue("右侧")()
            assertEquals("", chat.draft)
            assertEquals(original.extensions, chat.messages.first().extensions)
            actions.getValue("左侧")()
            assertEquals("左侧", chat.draft)
            assertEquals("左侧", chat.messages.first().extension("${prefix}0:0"))
            assertEquals("乙", chat.messages.first().extension("${prefix}1:0"))
            chat.draft = ""
            message = original.copy(interrupted = true)
            awaitCards()
            actions.getValue("左侧")()
            assertEquals("", chat.draft)
        }
    }

    @Test fun interruptedReplyKeepsPartialCardsAndFoldsOnlyEmptyOnes() = runBlocking {
        val plugin = object : MarkdownBlockPlugin by Card {
            @Composable
            override fun Render(
                source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
                choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
            ) {
                val report = LocalBlockDiagnostics.current
                val partial = source == "partial"
                SideEffect { report?.invoke(if (partial) "type-mismatch" else "parse-failed") }
                if (partial) Text("仍可阅读") else fallback()
            }
        }
        features = features.copy(markdown = plugin)
        val chat = conversation()
        val source = "broken\nlast line"
        chat.active.messages.clear()
        chat.active.messages.add(reply.copy(interrupted = true,
            text = "```openui-lang\npartial\n```\n\n```openui-lang\n$source"))
        val trace = RequestTrace("{}", "", "")
        log[chat.id, reply.id] = trace
        val cache = RenderCache()
        ImageComposeScene(320, 720) {
            CompositionLocalProvider(LocalRenderCache provides cache) {
                LuminaTheme(false) { Transcript(chat, {}, {}, {}, {}) }
            }
        }.use { scene ->
            var frame = 0L
            fun render() {
                Snapshot.sendApplyNotifications()
                scene.render(frame++ * 16_666_667L).close()
            }
            fun find(text: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text == text } == true }
            val label = "卡片无法显示 · 查看源码"
            withTimeout(5000) { do { render(); delay(5) } while (find(label) == null) }
            assertNotNull(find("仍可阅读"))
            assertNull(find(source))
            assertEquals(setOf("type-mismatch", "parse-failed"), trace.renderErrors.values.toSet())
            suspend fun cards() = assertNotNull(cache.heights.read(chat.id to reply.id)).cards
            val collapsed = cards()
            val second = chat.messages.first().text.lastIndexOf("```openui-lang")
            assertEquals(setOf(0, second), collapsed.keys)
            assertTrue(collapsed.values.all { it.width > 0 && it.height > 0 })
            assertTrue(assertNotNull(find(label)).config[SemanticsActions.OnClick].action!!.invoke())
            repeat(24) { render() }
            assertNotNull(find(source))
            assertEquals(collapsed[0], cards()[0])
            assertTrue(cards().getValue(second).height > collapsed.getValue(second).height)
            assertTrue(assertNotNull(find("收起源码")).config[SemanticsActions.OnClick].action!!.invoke())
            repeat(24) { render() }
            assertNull(find(source))
            assertEquals(collapsed, cards())
        }
    }

    @Test fun resizingCardAnimatesOnlyTheViewportAndCachesTheFinalHeight() = runBlocking {
        var target by mutableIntStateOf(60)
        val plugin = object : MarkdownBlockPlugin by Card {
            @Composable
            override fun Render(
                source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
                choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
            ) { Spacer(Modifier.size(100.dp, target.dp)) }
        }
        val chat = conversation()
        val blocks = MessageBlocks(chat, chat.active, reply, plugin, mutableStateOf(false))
        val cache = RenderCache()
        var shown = 0
        suspend fun saved() = cache.heights.read(chat.id to reply.id)
        ImageComposeScene(320, 640) {
            Column(Modifier.onSizeChanged { shown = it.height }.messageViewport()) {
                CompositionLocalProvider(LocalMessageBlocks provides blocks) {
                    val height = rememberMessageHeight(cache, chat.id, reply, reply.text, ReplyMessageStyle)
                    MarkdownBody(reply.text, Modifier, ReplyMessageStyle, cache, height)
                }
            }
        }.use { scene ->
            var frame = 0L
            fun frames(count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            withTimeout(5000) { while (saved()?.cards.isNullOrEmpty()) { frames(1); delay(5) } }
            frames(44)
            val initial = shown
            val card = assertNotNull(saved()).cards.values.single()
            target = 180
            frames(6)
            assertTrue(shown in initial + 1 until initial + 120)
            assertEquals(initial + 120, saved()?.pixels)
            assertEquals(card.height + 120, saved()?.cards?.values?.single()?.height)
            frames(44)
            assertEquals(initial + 120, shown)
            target = 60
            frames(6)
            assertTrue(shown in initial + 1 until initial + 120)
            assertEquals(initial, saved()?.pixels)
            frames(44)
            assertEquals(initial, shown)
        }
    }

    @Test fun longMarkdownKeepsCardHeightAcrossViewportChanges() = runBlocking {
        var target by mutableIntStateOf(64)
        var mounts = 0
        var active = false
        val plugin = object : MarkdownBlockPlugin by Card {
            @Composable
            override fun Render(
                source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
                choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
            ) {
                DisposableEffect(Unit) {
                    mounts++
                    active = true
                    onDispose { active = false }
                }
                Spacer(Modifier.size(120.dp, target.dp))
            }
        }
        val paragraphs = (1..50).joinToString("\n\n") { "**段落 $it**" + "山间松林".repeat(16) }
        val text = paragraphs + "\n\n" + reply.text + "\n\n" + paragraphs
        val message = reply.copy(text = text)
        val chat = conversation()
        val blocks = MessageBlocks(chat, chat.active, message, plugin, mutableStateOf(false))
        val cache = RenderCache()
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ImageComposeScene(320, 640) {
            scroll = rememberScrollState()
            CompositionLocalProvider(LocalMessageBlocks provides blocks) {
                val height = rememberMessageHeight(cache, chat.id, message, text, ReplyMessageStyle)
                Column(Modifier.verticalScroll(scroll).messageViewport()) {
                    MarkdownBody(text, Modifier, ReplyMessageStyle, cache, height)
                }
            }
        }.use { scene ->
            var time = 0L
            fun frames(n: Int) = repeat(n) { scene.render(time++ * 16_666_667L).close() }
            withTimeout(5000) {
                while (scroll.maxValue == Int.MAX_VALUE || scroll.maxValue < 2000) {
                    frames(1)
                    delay(3)
                }
                frames(44)
                scroll.scrollTo(scroll.maxValue / 2)
                while (!active || cache.heights.read(chat.id to message.id)?.cards.isNullOrEmpty()) {
                    frames(1)
                    delay(3)
                }
            }
            frames(44)
            val before = scroll.maxValue
            target = 184
            frames(6)
            assertTrue(scroll.maxValue in before + 1 until before + 120)
            frames(44)
            val full = scroll.maxValue
            assertEquals(before + 120, full)
            assertEquals(1, mounts)
            scroll.scrollTo(full)
            frames(5)
            assertFalse(active)
            assertEquals(full, scroll.maxValue)
            scroll.scrollTo(full / 2)
            frames(6)
            assertTrue(active)
            assertEquals(2, mounts)
            assertEquals(full, scroll.maxValue)
            scene.constraints = Constraints(maxWidth = 319, maxHeight = 640)
            withTimeout(5000) {
                while (cache.markdownSizes.misses < 2) {
                    frames(1)
                    assertTrue(active)
                    delay(3)
                }
            }
            frames(5)
            assertTrue(active)
            assertEquals(2, mounts)
        }
    }

    @Test fun visibleCachedCardsResumeTogetherWithoutRemountingDuringFling() = runBlocking {
        var mounts = 0
        var center = IntOffset.Zero
        var attached by mutableStateOf(true)
        var top by mutableIntStateOf(0)
        val flinging = mutableStateOf(true)
        val firstMount = Mutex()
        val plugin = object : MarkdownBlockPlugin by Card {
            @Composable
            override fun Render(
                source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
                choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
            ) {
                DisposableEffect(Unit) { mounts++; onDispose {} }
                Spacer(Modifier.size(32.dp).background(Color.Red).onGloballyPositioned {
                    center = it.boundsInRoot().center.round()
                })
            }
        }
        val chat = conversation()
        val messages = listOf(reply, reply.copy(id = 3, text = reply.text + "\n\n" + reply.text))
        val cache = RenderCache()
        var size = IntSize.Zero
        ImageComposeScene(320, 640) {
            if (attached) Column(Modifier.offset { IntOffset(0, top) }.onSizeChanged { size = it }) {
                for (message in messages) {
                    val blocks = remember { MessageBlocks(chat, chat.active, message, plugin, flinging, firstMount) }
                    CompositionLocalProvider(LocalMessageBlocks provides blocks) {
                        val height = rememberMessageHeight(cache, chat.id, message, message.text, ReplyMessageStyle)
                        MarkdownBody(message.text, Modifier, ReplyMessageStyle, cache, height)
                    }
                }
            }
        }.use { scene ->
            var frame = 0L
            fun render(): Float {
                Snapshot.sendApplyNotifications()
                return scene.render(frame++ * 16_666_667L).use {
                    it.toComposeImageBitmap().toPixelMap()[center.x, center.y].green
                }
            }
            withTimeout(5000) { while (cache.markdown.misses < 2) { render(); delay(5) } }
            repeat(5) { render() }
            assertEquals(0, mounts)
            for (message in messages) assertNull(cache.heights.read(chat.id to message.id))
            flinging.value = false
            withTimeout(5000) {
                while (mounts < 3) {
                    val before = mounts
                    render()
                    assertTrue(mounts - before <= 1)
                    delay(5)
                }
            }
            flinging.value = true
            repeat(3) { render() }
            val measured = size
            attached = false
            render()
            size = IntSize.Zero
            attached = true
            repeat(4) { render() }
            assertEquals(measured, size)
            assertEquals(3, mounts)
            top = 700
            render()
            flinging.value = false
            repeat(5) { render() }
            assertEquals(3, mounts)
            top = 0
            withTimeout(5000) { while (mounts == 3) { render(); delay(5) } }
            assertEquals(6, mounts)
            flinging.value = true
            val fade = List(14) { render().also { assertEquals(measured, size) } }
            assertTrue(fade.any { it > 0f && it < fade.first() }, fade.toString())
            assertEquals(0f, fade.last())
            flinging.value = false
            render()
            assertEquals(6, mounts)
            flinging.value = true
            attached = false
            render()
            scene.constraints = Constraints(maxWidth = 280, maxHeight = 640)
            attached = true
            repeat(4) { render() }
            assertEquals(6, mounts)
            flinging.value = false
            withTimeout(5000) { while (mounts < 9) { render(); delay(5) } }
            assertEquals(9, mounts)
        }
    }

    @Test fun attachmentIsOptionalAndNeverOverwritesAnExistingDraft() = withEmptyDatabase {
        val chat = conversation()
        chat.chooseBlock(chat.active, reply, "购买", data)
        chat.draft = "买三瓶"
        chat.chooseBlock(chat.active, reply, "离开", null)
        assertEquals("买三瓶", chat.draft)
        assertTrue(chat.preview.parts.any { Card.instruction in it.text })
        assertTrue(chat.preview.parts.any { it.text == reply.text })
        assertEquals("买三瓶\n\n$data", chat.preview.parts.single { it.purpose == PromptPurpose.Turn }.text)
        features = features.copy(uiLevel = OpenUILevel.Off)
        assertSame(Card, chat.markdownPlugin)
        assertFalse(chat.preview.parts.any { Card.instruction in it.text })
        chat.removeDraftData()
        assertEquals("买三瓶", chat.preview.parts.single { it.purpose == PromptPurpose.Turn }.text)
        chat.draft = ""
        features = ChatFeatures()
        chat.chooseBlock(chat.active, reply, "离开", data)
        assertEquals("", chat.draft)
    }

    @Test fun editInvalidatesOlderCallbacks() = withEmptyDatabase {
        val chat = conversation()
        chat.saveBlock(chat.active, reply, "a", "3")
        assertTrue(chat.editMessage(reply, "新正文"))
        chat.saveBlock(chat.active, reply, "a", "6")
        chat.chooseBlock(chat.active, reply, "离开", data)
        assertNull(chat.messages.first().extension(blockPrefix(chat.active.id) + "a"))
        assertEquals("", chat.draft)
    }

    private open class Requests : ChatClient {
        val parts = mutableListOf<List<PromptPart>>()
        val models = mutableListOf<String>()
        var judge: suspend () -> String = { """{"useOpenUI":true}""" }
        private var report: ((RequestTrace) -> Unit)? = null
        override fun withDiagnostics(report: (RequestTrace) -> Unit) = apply { this.report = report }
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(
            service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
        ): Int? {
            this.parts.add(parts)
            models.add(model.id)
            onSent()
            val response = if ("useOpenUI" in parts.first().text) {
                assertEquals(0, retries)
                assertEquals(64, model.maxOutput)
                judge()
            } else "收到"
            onText(response)
            report?.invoke(RequestTrace("{}", parts.last().text, response))
            return null
        }
    }

    private val log = RequestLog()
    private fun configured(requests: Requests) = conversation(client = requests).also { chat ->
        chat.library.apply {
            services["s"] = ChatService("s", "测试", "http://localhost", "")
            configs["m"] = ChatModel("m", "s", "chat", 8192, 512)
            configs["j"] = ChatModel("j", "s", "judge", 4096, 512)
            models[chat.id] = "m"
        }
    }

    private suspend fun Conversation.awaitIdle() {
        withTimeout(5000) { while (busy) delay(10) }
    }

    @Test fun levelPreservesPreviousSettingsUntilExplicitlyChanged() = withDatabase { path ->
        reopen(path) { state ->
            val settings = state.plugins.native.storage("luminaweave.openui")
            assertEquals(OpenUILevel.Auto, settings.openUILevel)
            settings.put("auto", "false")
            assertEquals(OpenUILevel.Always, settings.openUILevel)
            settings.put("generate", "false")
            assertEquals(OpenUILevel.Off, settings.openUILevel)
            settings.openUILevel = OpenUILevel.Prefer
        }
        reopen(path) { state ->
            assertEquals(OpenUILevel.Prefer, state.plugins.native.storage("luminaweave.openui").openUILevel)
        }
    }

    @Test fun preferGuidesBothRequestsAndAlwaysSkipsTheJudge() = runBlocking {
        val requests = Requests()
        val chat = configured(requests)
        features = features.copy(uiLevel = OpenUILevel.Prefer, uiModel = "j")
        chat.draft = "检查信箱"
        assertTrue(chat.preview.parts.none { Card.instruction in it.text })
        val prefer = "${Card.instruction}\n\n${OpenUILevel.Prefer.guidance}"
        assertEquals(prefer, chat.optionalUIInstruction)
        chat.send(this)
        chat.awaitIdle()
        assertEquals(listOf("j", "m"), requests.models)
        assertContains(requests.parts.first().first().text, assertNotNull(OpenUILevel.Prefer.question))
        val format = requests.parts.last().single { it.purpose == PromptPurpose.Format }.text
        assertContains(format, prefer)
        requests.judge = { """{"useOpenUI":false}""" }
        chat.draft = "谢谢"
        chat.send(this)
        chat.awaitIdle()
        assertTrue(requests.parts.last().none { Card.instruction in it.text })

        features = features.copy(uiLevel = OpenUILevel.Always)
        chat.draft = "再见"
        assertNull(chat.optionalUIInstruction)
        val always = "${Card.instruction}\n\n${OpenUILevel.Always.guidance}"
        assertTrue(chat.preview.parts.any { always in it.text })
        chat.send(this)
        chat.awaitIdle()
        assertEquals(listOf("j", "m", "j", "m", "m"), requests.models)
        assertTrue(requests.parts.last().any { always in it.text })
        features = features.copy(uiLevel = OpenUILevel.Off)
        chat.draft = "离开"
        chat.send(this)
        chat.awaitIdle()
        assertEquals(6, requests.parts.size)
        assertTrue(requests.parts.last().none { Card.instruction in it.text })
        assertSame(Card, chat.markdownPlugin)
    }

    @Test fun judgeRunsOncePerSendAndRegenerationWithNoFormValuesOrCardSource() = runBlocking {
        features = features.copy(uiLevel = OpenUILevel.Auto, uiModel = "j")
        val requests = Requests()
        val chat = configured(requests)
        chat.chooseBlock(chat.active, reply, "改成购买表单", data)
        assertTrue(chat.preview.parts.none { Card.instruction in it.text })
        val auto = "${Card.instruction}\n\n${OpenUILevel.Auto.guidance}"
        assertEquals(auto, chat.optionalUIInstruction)
        assertTrue(requests.parts.isEmpty())
        chat.send(this)
        chat.awaitIdle()
        assertEquals(listOf("j", "m"), requests.models)
        assertContains(requests.parts.first().first().text, assertNotNull(OpenUILevel.Auto.question))
        val context = requests.parts.first().last().text
        assertContains(context, "[OpenUI]")
        assertContains(context, "改成购买表单")
        assertFalse("药水" in context || "formState" in context || "root =" in context)
        assertEquals(1, requests.parts.last().count { auto in it.text })
        assertTrue(requests.parts.last().any { data in it.text })
        val trace = log[chat.id, chat.messages.last().id]!!
        assertEquals(context, trace.uiDecision?.request)
        assertContains(trace.overview, "已加入 OpenUI")

        requests.judge = { """{"useOpenUI":false}""" }
        chat.draft = "新的草稿"
        chat.regenerate(this, chat.messages.last())
        chat.awaitIdle()
        assertEquals(listOf("j", "m", "j", "m"), requests.models)
        assertEquals(context, requests.parts[2].last().text)
        assertTrue(requests.parts.last().none { Card.instruction in it.text })
        assertTrue(requests.parts.last().any { data in it.text })
    }

    @Test fun decisionsForBookAndCardRunOnlyAtSend() = runBlocking {
        features = features.copy(uiLevel = OpenUILevel.Auto)
        val queries = mutableListOf<String>()
        val requests = object : Requests() {
            override suspend fun decisions(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject {
                assertEquals("j", model.id)
                val key = task.questions.keys.single()
                queries.add(key)
                return buildJsonObject { putJsonObject(key) { put("noul", 0.9) } }
            }
        }
        val chat = configured(requests)
        chat.library.apply {
            configs["j"] = configs.getValue("j").copy(modalities = Modalities(output = setOf(Modality.Decisions)))
            models[TaskModel.Decision.slot] = "j"
            globalBooks.add("city")
            worldBooks["city"] = WorldBook("city", "城市", listOf(
                WorldEntry("城门", "城门设有守卫", rules = EntryRules(aiCondition = "主角已进入王城"))
            ))
        }
        chat.draft = "抵达王城"
        assertTrue(chat.preview.parts.none { "城门设有守卫" in it.text })
        assertTrue(queries.isEmpty())
        chat.send(this)
        chat.awaitIdle()
        assertEquals(listOf("useOpenUI", "q0"), queries)
        val sent = requests.parts.single()
        assertEquals(1, sent.count { Card.instruction in it.text })
        assertEquals(1, sent.count { "城门设有守卫" in it.text })
    }

    @Test fun invalidUnavailableOrFailedJudgeStillSendsOrdinaryChat() = runBlocking {
        features = features.copy(uiLevel = OpenUILevel.Auto)
        val requests = Requests()
        val chat = configured(requests)
        suspend fun send() {
            chat.draft = "继续"
            chat.send(this)
            chat.awaitIdle()
            assertEquals("收到", chat.messages.last().text)
            assertTrue(requests.parts.last().none { Card.instruction in it.text })
        }
        requests.judge = { """{"useOpenUI":"true"}""" }
        send()
        requests.judge = { throw ChatFailure("不可用") }
        send()
        features = features.copy(uiModel = "missing")
        send()
        features = ChatFeatures(markdown = Card)
        send()
        assertEquals(List(6) { "m" }, requests.models)
    }

    @Test fun oversizedOptionalInstructionsDoNotBlockChat() = runBlocking {
        val large = object : MarkdownBlockPlugin by Card {
            override val instruction = Card.instruction.repeat(10000)
        }
        features = features.copy(markdown = large, uiLevel = OpenUILevel.Auto)
        val requests = Requests()
        val chat = configured(requests)
        chat.draft = "购买"
        chat.send(this)
        chat.awaitIdle()
        assertEquals(listOf("m", "m"), requests.models)
        assertTrue(requests.parts.last().none { Card.instruction in it.text })
        assertContains(log[chat.id, chat.messages.last().id]!!.overview, "预算不足")
    }

    @Test fun draftChangeDuringJudgementCancelsTheMainRequest() = runBlocking {
        features = features.copy(uiLevel = OpenUILevel.Auto)
        val requests = Requests()
        val chat = configured(requests)
        requests.judge = {
            assertTrue(chat.judgingUI)
            chat.draft = "改为离开"
            """{"useOpenUI":true}"""
        }
        chat.draft = "购买"
        chat.send(this)
        chat.awaitIdle()
        assertFalse(chat.judgingUI)
        assertEquals("改为离开", chat.draft)
        assertEquals(1, requests.parts.size)
    }

    @Test fun onlyConfirmedDataReachesTheModelAndRegenerationUsesTheOriginalTurn() = runBlocking {
        val calls = Requests()
        val chat = configured(calls)
        val requests = calls.parts
        suspend fun turn(): String {
            withTimeout(5000) { while (chat.busy) delay(10) }
            return requests.last().single { it.purpose == PromptPurpose.Turn }.text
        }
        chat.chooseBlock(chat.active, reply, "取消", data)
        chat.removeDraftData()
        chat.send(this)
        assertEquals("取消", turn())
        assertTrue(requests.first().none { data in it.text })
        chat.chooseBlock(chat.active, reply, "确认", data)
        chat.send(this)
        assertEquals("确认\n\n$data", turn())
        chat.draft = "下一轮"
        chat.regenerate(this, chat.messages.last())
        assertEquals("确认\n\n$data", turn())
        assertEquals(3, requests.size)
    }

    @Test fun branchStateAndSubmittedDataSurviveRestart() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val chat = conversation(store)
        store.insert(listOf(chat))
        val origin = chat.active
        chat.saveBlock(origin, reply, "a", "3")
        chat.saveBlock(origin, reply, "b", "7")
        chat.select(origin, reply.id)
        chat.chooseBlock(origin, reply, "购买", data)
        assertEquals(data, store.history(1, chat.role)!!.paths.single().draftData)
        chat.send(this)
        chat.stop()
        val branch = chat.active
        assertNotSame(origin, branch)
        assertEquals("3", branch.messages.first().extension(blockPrefix(branch.id) + "a"))
        chat.saveBlock(branch, reply, "a", "5")
        chat.chooseBlock(origin, reply, "过期", data)
        assertEquals("", chat.draft)
        assertNull(branch.draftData)
        assertEquals("购买", chat.messages.last().text)
        assertEquals(data, chat.messages.last().extension(TurnData))
        assertEquals("购买\n\n$data", chat.preview.parts.single { it.purpose == PromptPurpose.Turn }.text)
        chat.draft = "下一轮"
        assertEquals(1, chat.preview.parts.count { data in it.text && it.purpose == PromptPurpose.History })
        store.close().join()
        assertFalse(store.failed)

        val reopened = ChatStore(path)
        val paths = reopened.history(1, chat.role)!!.paths
        reopened.close().join()
        val message = paths.first().messages.first()
        assertEquals("3", message.extension(blockPrefix(origin.id) + "a"))
        assertEquals("5", message.extension(blockPrefix(branch.id) + "a"))
        assertEquals("7", message.extension(blockPrefix(branch.id) + "b"))
        assertEquals(data, paths.last().messages.last().extension(TurnData))
        assertNull(paths.first().draftData)
    }

    @Test fun separateScriptGenerationDoesNotAttachUnsentData() {
        val chat = configured(Requests())
        chat.chooseBlock(chat.active, reply, "确认", data)
        val params = buildJsonObject { put("user_input", "确认") }
        val parts = chat.promptPlan(input = "确认").tavernPrompts("generate", params)
        assertEquals("确认", parts.single { it.purpose == PromptPurpose.Turn }.text)
        assertTrue(chat.preview.parts.any { data in it.text })
    }

    @Test fun judgeOmitsLongFenceRecognizedByRenderer() = runBlocking {
        val fenced = "````openui-lang\nroot = Text(\"私密卡片内容\")\n````"
        features = features.copy(uiLevel = OpenUILevel.Auto, uiModel = "j")
        val requests = Requests()
        val chat = configured(requests)
        assertTrue(chat.editMessage(reply, fenced))
        chat.draft = "检查"
        chat.send(this)
        chat.awaitIdle()
        val context = requests.parts.first().last().text
        assertContains(context, "[OpenUI]")
        assertFalse("私密卡片内容" in context)
    }

    @Test fun rewindRestoresAttachedInput() = runBlocking {
        val chat = configured(Requests())
        chat.chooseBlock(chat.active, reply, "购买", data)
        chat.send(this)
        chat.awaitIdle()
        val original = chat.messages.last { it.fromUser }
        assertEquals(data, original.extension(TurnData))
        chat.chooseBlock(chat.active, reply, "其他", "{}")
        assertFalse(chat.rewindToEdit(original))
        assertEquals("其他", chat.draft)
        assertEquals("{}", chat.active.draftData)
        chat.draft = ""
        assertTrue(chat.rewindToEdit(original))
        assertEquals("购买", chat.draft)
        assertEquals(data, chat.active.draftData)
        assertTrue(chat.preview.parts.any { data in it.text })
    }

    @Test fun disablingOpenUIStopsPendingFallback() = runBlocking {
        features = features.copy(uiLevel = OpenUILevel.Auto)
        val requests = object : Requests() {
            override suspend fun decisions(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject {
                features = ChatFeatures()
                throw ChatFailure("不可用")
            }
        }
        val chat = configured(requests)
        chat.library.apply {
            configs["j"] = configs.getValue("j").copy(modalities = Modalities(output = setOf(Modality.Decisions)))
            models[TaskModel.Decision.slot] = "j"
        }
        chat.draft = "确认"
        chat.send(this)
        chat.awaitIdle()
        assertNull(features.markdown)
        assertTrue(requests.parts.isEmpty())
        assertEquals("确认", chat.draft)
    }
}
