package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.request.composeRequest
import io.github.kineks0_0.luminaweave.app.plugins.request.previewRequest
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.chat.StructuredReply
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import kotlinx.coroutines.*
import kotlin.test.*

class PluginPromptTest {
    private val options = """{"choices":["沿码头追问","留在原地"]}"""
    private val answer = "阿岚望向船尾。\n<lw-data>$options</lw-data>"
    private val client = object : ChatClient {
        val calls = mutableListOf<List<PromptPart>>()
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
            retries: Int, onSent: () -> Unit, onText: (String) -> Unit,
            effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            calls.add(parts)
            onSent()
            if (parts.any { it.source.endsWith("地图输出") }) onText("（12，8）")
            else if (parts.any { "lw-plugin" in it.text }) {
                """<lw-reply>阿岚望向船尾。</lw-reply><lw-plugin id="luminaweave.visual-novel">$options</lw-plugin>"""
                    .chunked(3).forEach(onText)
            } else answer.chunked(3).forEach(onText)
            return null
        }
    }

    private suspend fun AppState.setup(name: String): PluginPackage {
        open(chats.first { it.title == "东岸来信" })
        val model = ChatModel("test", "service", "test-model", 4096, 512)
        configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
        val plugin = if (name == "visual-novel") plugins.enableBuiltIn(name) else plugins.installAndEnable(sample(name))
        plugins.setOverride(plugin, current, true)
        return plugin
    }

    @Test
    fun globalTavernAdapterUsesPromptTextWithoutChangingStoredMessages() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"渡船","description":"港城","extensions":{"regex_scripts":[
            {"findRegex":"帝都","replaceString":"王都","placement":[1],"promptOnly":true},
            {"findRegex":"船尾","replaceString":"夜泊","placement":[2],"promptOnly":true,"minDepth":1,"maxDepth":1},
            {"findRegex":"帝都","replaceString":"旧城","placement":[1],"markdownOnly":true}]},
            "character_book":{"name":"地名","entries":[
                {"keys":["王都"],"content":"城门已开"},{"keys":["夜泊"],"content":"码头亮灯"},
                {"keys":["旧城"],"content":"只供显示"}]}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                assertTrue(state.saveCharacter(card, true))
                val chat = state.current
                val model = ChatModel("test", "service", "test-model", 4096, 512)
                state.configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
                assertFalse(state.developerMode)
                state.plugins.enableTavern(false)
                chat.draft = "帝都"
                assertFalse(chat.preview.parts.any { it.purpose == PromptPurpose.WorldBook })
                state.plugins.enableTavern(true)
                val preview = chat.preview.parts
                assertEquals("城门已开", preview.single { it.purpose == PromptPurpose.WorldBook }.text)
                assertEquals("王都", preview.single { it.purpose == PromptPurpose.Turn }.text)
                assertEquals(preview, chat.draftPlan.compose(debug = true).parts)
                val local = WorldBook("plugin", "局部", listOf(WorldEntry("地名", "旧址", listOf("帝都"))))
                assertEquals("旧址", worldBookComponent(listOf(local)).evaluate(chat.draftPlan.input).parts.single().text)
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertEquals(preview, client.calls.single { parts -> parts.any { it.purpose == PromptPurpose.Turn } })
                assertEquals("帝都", chat.messages.first().text)
                assertEquals("旧城", chat.displayText(chat.messages.first(), 1))
                val retry = chat.promptPlan(chat.messages.dropLast(1), "").compose()
                assertTrue(retry.parts.any { it.text == "城门已开" })
                assertTrue(chat.buildPrompt(input = "继续").any { it.text == "码头亮灯" })
                assertTrue(chat.messages.last().text.contains("船尾"))
            }
            reopen(path, client) { state ->
                val chat = state.current
                assertTrue(chat.tavernEnabled)
                assertTrue(state.chats.all { it.tavernEnabled })
                assertTrue(chat.buildPrompt(input = "继续").any { it.text == "码头亮灯" })
                state.plugins.enableTavern(false)
                assertFalse(chat.buildPrompt(input = "继续").any { it.purpose == PromptPurpose.WorldBook })
            }
        }
    }

    @Test
    fun promptAdapterFollowsThePluginSwitchAndDoesNotRequireAView() = runBlocking {
        val state = AppState(false)
        state.restore()
        val plugins = state.plugins
        val chat = state.current
        plugins.enableTavern(false)
        val adapter = PluginPackage("""{"id":"test.scan","name":"扫描","version":"1","entry":"main.js","sdk":1,
            "declarations":[{"name":"prompt.compose","purpose":"扫描提示词"}],"prompt":{"scanAfterRegex":true}}""",
            "host.onSession(() => {})")
        val enabled = plugins.installAndEnable(adapter)
        assertFalse(chat.draftPlan.input.scan.afterRegex)
        plugins.setOverride(enabled, chat, true)
        assertTrue(chat.draftPlan.input.scan.afterRegex)
        assertNull(plugins.selected(chat))
        val view = SelectedView(plugins.enableBuiltIn("visual-novel"), ViewSlot.Chat)
        plugins.setOverride(view.plugin, chat, true)
        plugins.select(chat, view)
        assertTrue(chat.draftPlan.input.scan.afterRegex)
        assertNotNull(chat.draftPlan.input.local)
        plugins.enable(enabled, false)
        assertFalse(chat.draftPlan.input.scan.afterRegex)
        assertEquals(view, plugins.selected(chat))
    }

    @Test
    fun streamedBodyAndExtensionAreSeparatedAtEveryBoundary() {
        for (i in 0..answer.length) {
            val text = StringBuilder()
            val decoder = StructuredReply { text.append(it) }
            decoder.append(answer.take(i))
            decoder.append(answer.drop(i))
            assertEquals(options, decoder.finish())
            assertEquals("阿岚望向船尾。", text.toString().trimEnd())
        }
        for (suffix in listOf("broken", "not json</lw-data>", "[1]</lw-data>")) {
            val text = StringBuilder()
            val decoder = StructuredReply { text.append(it) }
            decoder.append("原文<lw-data>$suffix")
            assertNull(decoder.finish())
            assertEquals("原文", text.toString())
        }
    }

    @Test
    fun onlyActiveExperienceChangesTheActualRequestAndRestoredOptionsMatchItsBody() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val plugin = state.setup("visual-novel")
                val chat = state.current
                val other = state.chats[1].preview
                chat.draft = "我们去东岸码头吧"
                val plain = chat.preview
                val view = SelectedView(plugin, ViewSlot.Chat)
                state.plugins.select(chat, view)
                val parts = chat.preview.parts
                assertEquals(2, parts.count { it.source.startsWith("剧情阅读") })
                assertEquals(1, parts.count { it.text == chat.draft })
                assertEquals(other, state.chats[1].preview)
                state.plugins.select(chat, null)
                assertEquals(plain, chat.preview)
                state.plugins.select(chat, view)
                val settings = state.library.settingsFor(chat.preset)
                state.updatePreset(chat.preset, settings.copy(blocks = settings.blocks.map {
                    if (it.type == BlockType.Format) it.copy(enabled = false) else it
                }))
                assertTrue(chat.preview.parts.none { "lw-plugin" in it.text })
                state.updatePreset(chat.preset, settings)
                assertTrue(client.calls.isEmpty())
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertEquals(parts, client.calls.single())
                assertEquals(parts, chat.lastRequest!!.parts)
                assertEquals("阿岚望向船尾。", chat.messages.last().text)
                assertEquals(options, chat.messages.last().extension(plugin.owner))
                assertTrue(chat.preview.parts.none { "沿码头追问" in it.text })
            }
            reopen(path, client) { state ->
                val chat = state.current
                val view = assertNotNull(state.plugins.selected(chat))
                val message = chat.messages.last()
                assertEquals("阿岚望向船尾。", message.text)
                val data = message.extension(view.plugin.owner)
                assertEquals(options, data)
                assertNotNull(view.plugin.native)
                assertTrue(chat.editMessage(message, "灯灭了。"))
                assertNull(chat.messages.last().extension(view.plugin.owner))
                state.plugins.enable(view.plugin, false)
                assertTrue(chat.lastRequest!!.parts.any { it.source.startsWith("剧情阅读") })
                assertTrue(chat.preview.parts.none { it.source.startsWith("剧情阅读") })
            }
        }
    }

    @Test
    fun installedShelfTimelineNovelAndMapRemainIndependentAfterRestart() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val novel = state.setup("visual-novel")
                val plugins = state.plugins
                val chat = state.current
                val timeline = plugins.installAndEnable(sample("timeline-session"))
                val shelf = plugins.enableBuiltIn("role-shelf")
                val map = plugins.installAndEnable(sample("harbor-map"))
                plugins.setOverride(timeline, chat, true)
                plugins.setOverride(map, chat, true)
                plugins.select(null, SelectedView(shelf, ViewSlot.Home))
                plugins.select(chat, SelectedView(novel, ViewSlot.Chat))
                chat.draft = "去东岸码头"
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                val sent = assertNotNull(chat.lastRequest)
                val reply = chat.messages.last()
                assertEquals(options, reply.extension(novel.owner))
                chat.draft = "等船"
                val preview = plugins.previewRequest(map, chat, "derived", "东岸码头")
                assertTrue(preview.result.parts.none { "lw-data" in it.text || "沿码头追问" in it.text })
                assertEquals(1, client.calls.size)
                state.runPluginRequest(preview)
                assertSame(sent, chat.lastRequest)
                assertTrue(chat.editMessage(reply, "阿岚递来船票。"))
                withTimeout(5000) { while (chat.messages.last().extension(timeline.owner) == null) delay(10) }
                assertNull(chat.messages.last().extension(novel.owner))
                assertEquals(1, plugins.runtime(timeline)?.edits)
                plugins.uninstall(map)
            }
            reopen(path, client) { state ->
                val chat = state.current
                val plugins = state.plugins
                val timeline = plugins.installed.single { it.id == "example.timeline" }
                assertEquals("第1版 · 阿岚递来船票。", chat.messages.last().extension(timeline.owner))
                assertEquals("等船", chat.draft)
                assertEquals(client.calls.first(), chat.lastRequest?.parts)
                assertEquals(2, client.calls.size)
                assertEquals(1, plugins.installed.count { !it.builtIn })
                plugins.enable(assertNotNull(plugins.selected()).plugin, false)
                assertNull(plugins.selected())
                assertEquals(ViewSlot.Chat, plugins.selected(chat)?.slot)
                assertTrue(state.chats.drop(1).none { plugins.selected(it) != null || plugins.active(timeline, it) })
            }
        }
    }

    @Test
    fun mapUsesItsOwnBookAndOnlyExplicitSendInvokesTheClient() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val plugin = state.setup("harbor-map")
                val chat = state.current
                val query = "东岸码头"
                val schedule = "末班船在日落时离港"
                val coordinate = "东岸码头坐标（12，8）"
                val settings = state.library.settingsFor(chat.preset)
                state.updatePreset(chat.preset, settings.move(settings.blocks.lastIndex, 0))
                val book = WorldBook("port", "港城设定", listOf(WorldEntry("船期", schedule, listOf(query))))
                assertTrue(state.saveBook(book))
                chat.draft = query
                val books = state.library.worldBooks.toMap()
                val before = chat.preview
                val history = chat.messages.toList()
                val derived = state.plugins.previewRequest(plugin, chat, "derived", query)
                val empty = state.plugins.previewRequest(plugin, chat, "standalone", query)
                assertTrue(before.parts.any { it.text == schedule })
                assertTrue(before.parts.none { it.text == coordinate })
                assertTrue(derived.result.parts.any { it.text == schedule })
                assertTrue(derived.result.parts.any { it.text == coordinate })
                assertEquals(1, derived.result.parts.count { it.text == query })
                assertEquals(PromptPurpose.Turn, before.parts.first().purpose)
                assertEquals(PromptPurpose.Turn, derived.result.parts.last().purpose)
                assertEquals(3, empty.result.parts.size)
                assertEquals(coordinate, empty.result.parts.first().text)
                assertEquals(empty.result, empty.plan.compose())
                assertTrue(client.calls.isEmpty())
                assertEquals("会话地图 · （12，8）", state.runPluginRequest(derived))
                assertEquals(derived.result.parts, client.calls.single())
                assertEquals(books, state.library.worldBooks.toMap())
                assertEquals(before, chat.preview)
                assertEquals(history, chat.messages.toList())
                assertNull(chat.lastRequest)
                assertTrue(state.saveBook(book.copy(entries = emptyList())))
                assertFails { state.runPluginRequest(derived) }
                state.library.configs["test"] = empty.model!!.copy(capacity = 513)
                val oversized = state.plugins.previewRequest(plugin, chat, "standalone", query)
                assertFails { state.runPluginRequest(oversized) }
                state.library.configs["test"] = empty.model
                chat.select(chat.branches[1])
                assertFails { state.runPluginRequest(derived) }
                chat.select(chat.branches[0])
                val previewOnly = plugin.copy(manifest = plugin.manifest.replace(RequestModel, "unknown"))
                state.plugins.install(previewOnly)
                assertFails { state.runPluginRequest(empty) }
                val updated = state.plugins.installed.single { it.id == plugin.id }
                val denied = state.plugins.previewRequest(updated, chat, "standalone", query)
                assertFails { state.runPluginRequest(denied) }
                val standaloneOnly = plugin.copy(manifest = plugin.manifest.replace(ReadMessage, "unknown"))
                assertFails { state.plugins.install(standaloneOnly) }
                assertTrue(updated.allows(ReadMessage))
                assertFails { standaloneOnly.composeRequest("derived", query) }
                assertEquals(empty.result, standaloneOnly.composeRequest("standalone", query).compose())
                assertEquals(1, client.calls.size)
            }
        }
    }
}
