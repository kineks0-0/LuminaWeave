package io.github.kineks0_0.luminaweave.app.art

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.platform.portraitPng
import io.github.kineks0_0.luminaweave.app.plugins.request.replyImages
import io.github.kineks0_0.luminaweave.data.local.plugin.readBuiltInPlugins
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.data.remote.OpenAIChatClient
import io.github.kineks0_0.luminaweave.data.remote.ImageApi
import io.github.kineks0_0.luminaweave.data.remote.ImageClient
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.character.ArtReferences
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ArtIntegrationTest {
    private val model = ChatModel("test", "model", "text", 8192, 512)
    private val service = ChatService("model", "test", "http://localhost", "")
    private fun AppState.addImageService(url: String) {
        val provider = ChatService("drawing", "生图", url, "")
        val config = model.copy(id = "image", serviceId = provider.id, modelId = "mock",
            modalities = Modalities(output = setOf(Modality.Image)))
        configureModel(config.item(""), provider, config)
    }

    private val calls = mutableListOf<List<PromptPart>>()
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
            retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
            onReasoning: ((String) -> Unit)?): Int? {
            calls.add(parts)
            onSent()
            onText(when {
                "JSON 数组" in parts.last().text -> """["画面"]"""
                "绘画提示词正文" in parts.last().text -> "画面"
                else -> "走进雨中"
            })
            return null
        }
    }

    @Test
    fun drawingPromptFormats() {
        val scene = listOf("雨夜街道")
        assertEquals(scene, drawingPrompts("雨夜街道", true))
        assertEquals(scene, drawingPrompts("<think>构图</think>\n```text\n雨夜街道\n```", true))
        assertEquals(scene, drawingPrompts("""{"prompt":"雨夜街道"}""", true))
        assertEquals(scene, drawingPrompts("""{"prompts":[{"prompt":"雨夜街道"}]}""", false))
        assertEquals(scene, drawingPrompts("场景：<image>雨夜街道</image>", false))
        assertEquals(emptyList(), drawingPrompts("[]", false))
        assertFailsWith<IllegalStateException> { drawingPrompts("继续对话", false) }
        assertFailsWith<IllegalStateException> { drawingPrompts("<think>构图</think>", true) }
        val error = assertFailsWith<IllegalStateException> { drawingPrompts("""{"error":"无效"}""", true) }
        assertContains(error.message.orEmpty(), "无效")
    }

    @Test
    fun groupsMatchOnceAndSkipUnnecessaryJudgement() = runBlocking {
        val plugin = readBuiltInPlugins().single { it.id == ArtPluginId }
        assertSame(IllustrationPlugin, plugin.native)
        assertTrue(plugin.script.isEmpty())
        assertEquals(setOf(ReadMessage, ReplyEvents, ComposePrompt, RequestModel, GenerateImage), plugin.declarations.keys)
        val groups = listOf(ArtGroup(count = 2, tag = true, interval = 5),
            ArtGroup(judge = true, interval = 5, all = true), ArtGroup(tag = true, judge = true),
            ArtGroup(enabled = false, interval = 1))
        val tagged = "<image>远景</image>雨夜<image>特写</image>"
        val plans = plugin.replyImages(2, tagged, 5, groups, emptyList()).plans
        assertEquals(listOf(0, 1, 2), plans.map { it.index })
        assertEquals(listOf(false, true, false), plans.map { it.judge })
        assertEquals(2, plugin.replyImages(2, tagged, 3, groups, emptyList()).plans.size)
        assertTrue(plugin.replyImages(2, "雨", 3, groups, emptyList()).plans.single().judge)
    }

    @Test
    fun shortcutFollowsTheReadingPositionAndBranch() = runBlocking {
        val chat = sampleState().chats.first { it.title == "东岸来信" }
        val branch = chat.active
        val first = branch.messages.last()
        val latest = ChatMessage(4, 3, false, "走进屋内")
        branch.messages.addAll(listOf(ChatMessage(3, first.id, true, "进门"), latest,
            ChatMessage(5, 4, true, "然后呢？"), ChatMessage(6, 5, false, "中断", interrupted = true),
            ChatMessage(7, 6, false, "隐藏", extensions = hiddenExtension(0)),
            ChatMessage(8, 7, false, "停止", extensions = mapOf(StoppedReply to MessageExtension(0, "1")))))
        assertSame(latest, chat.illustrationTarget())
        chat.select(branch, 3)
        assertSame(first, chat.illustrationTarget())
        chat.select(branch, 1)
        assertNull(chat.illustrationTarget())
        chat.select(chat.branches.last())
        assertSame(chat.messages.last(), chat.illustrationTarget())
        chat.draft = "继续"
        chat.send(this)
        assertTrue(chat.generating)
        assertNull(chat.illustrationTarget())
        chat.select(branch)
        assertSame(latest, chat.illustrationTarget())
        chat.stop()
    }

    @Test
    fun externalPluginReceivesOnlyGrantedFieldsAndReturnsTaskId() = runBlocking {
        val script = """host.onReplyCompleted(event => {
            if (event.text !== undefined) throw Error("unexpected read")
            host.generateImage({prompt:"海",referenceIds:event.referenceIds})
        })"""
        val plugin = PluginPackage("""{"id":"art","entry":"main.js","sdk":1,"version":"1","name":"海",
            "declarations":[{"name":"reply.completed","purpose":"reply"},{"name":"image.generate","purpose":"art"}]}""", script)
        val job = plugin.replyImages(8, "消息", 1, emptyList(), listOf("ref:0")).requests.single().jsonObject
        assertTrue(job.string("taskId").isNotBlank())
        assertEquals("海", job.string("prompt"))
        assertFails { plugin.copy(manifest = plugin.manifest.replace(GenerateImage, "other"))
            .replyImages(8, "消息", 1, emptyList(), emptyList()) }
        Unit
    }

    @Test
    fun snapshotBelongsToOneGroupOnlyAndUsesActualReply() = runBlocking {
        val state = sampleState()
        val tasks = ImageTasks(state, this, client, {})
        val parts = listOf(PromptPart("system", "世界书：蓝色雨衣"), PromptPart("user", "出门"))
        val snapshot = RequestSnapshot(1, 1, parts)
        val group = ArtGroup()
        assertEquals(listOf("画面"), tasks.compose(group, true, "指令甲", "回复", Role.Lan, model, service, snapshot).first)
        tasks.compose(group.copy(snapshot = false), false, "指令乙", "回复", Role.Lan, model, service, snapshot)
        assertEquals(parts, calls[0].take(2))
        assertEquals(1, calls[0].count { it.text == "回复" })
        assertTrue(calls[1].none { "世界书" in it.text || "指令甲" in it.text })
        assertTrue(tasks.compose(group, false, "指令甲", "回复", Role.Lan, model, service, null).second.isNotEmpty())
    }

    @Test
    fun backgroundOmitsHiddenRepliesAndManualIllustrationUsesTheSpecifiedText() = runBlocking {
        val state = sampleState()
        state.configureModel(model.item(""), service, model)
        val chat = state.current
        val hidden = ChatMessage(1, 0, false, "幕后记录", extensions = hiddenExtension(0))
        chat.active.messages.add(hidden)
        val tasks = ImageTasks(state, this, client, {})
        tasks.composeForChat(chat, null, ArtGroup(), "夜景")
        assertTrue(calls.single().none { "幕后记录" in it.text })
        tasks.composeForChat(chat, hidden, ArtGroup(), "手动指定画面")
        assertTrue(calls.last().any { it.text == "手动指定画面" })
    }

    @Test
    fun completeReplyTriggersOnceAndOnlyEnabledGroupSeesMainRequest() = withDatabase { path ->
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = AtomicInteger()
        val png = Base64.encode(portraitPng(null, "雨"))
        server.createContext("/v1/images/generations") { exchange ->
            requests.incrementAndGet()
            val _ = exchange.requestBody.readBytes()
            val body = """{"data":[{"b64_json":"$png"}]}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            withContext(Dispatchers.Main.immediate) {
                reopen(path, client) { state ->
                    state.open(state.chats.first { it.title == "东岸来信" })
                    val chat = state.current
                    val plugin = state.plugins.enableBuiltIn("illustration")
                    assertTrue(state.imageTasks.enabled())
                    assertFalse(state.imageTasks.automatic(chat))
                    state.plugins.setOverride(plugin, chat, true)
                    state.configureModel(model.item("test"), service, model)
                    state.addImageService("http://127.0.0.1:${server.address.port}/v1")
                    state.art.setRules(listOf(ArtGroup("A", interval = 1), ArtGroup("B", judge = true, snapshot = false)))
                    chat.draft = "请带上那把红伞"
                    chat.send(this)
                    withTimeout(8000) { while (chat.busy || state.imageTasks.busy) delay(10) }
                    assertTrue(state.imageTasks.errors.isEmpty(), state.imageTasks.errors.toString())
                    val reply = chat.messages.last()
                    assertEquals("走进雨中", reply.text)
                    assertEquals(3, calls.size)
                    assertEquals(calls[0], calls[1].dropLast(2))
                    assertTrue(calls[2].none { "那把红伞" in it.text })
                    val pictures = state.art.list(chat.id, reply.id)
                    assertEquals(listOf("A", "B"), pictures.map { it.group })
                    assertTrue(pictures.all { it.image.isNotEmpty() }, pictures.toString())
                    assertEquals(2, requests.get())
                    assertEquals(calls[0], chat.lastRequest?.parts)
                    val manual = state.imageTasks.composeForChat(chat, reply, ArtGroup(), reply.text)
                    assertEquals(listOf("画面"), manual.first)
                    assertEquals(calls[0], calls.last().dropLast(2))
                    assertEquals(reply.text, calls.last().dropLast(1).last().text)
                    val background = state.imageTasks.composeForChat(chat, null, ArtGroup(), "雨夜街道，无文字")
                    assertEquals(listOf("画面"), background.first)
                    assertEquals(calls[0], calls.last().dropLast(2))
                    assertEquals(reply.text, calls.last()[calls.last().lastIndex - 1].text)
                    assertContains(calls.last().last().text, "雨夜街道，无文字")
                    val earlier = ChatMessage(0, reply.parentId - 1, false, "雨前")
                    state.imageTasks.composeForChat(chat, earlier, ArtGroup(), earlier.text)
                    assertTrue(calls.last().none { "那把红伞" in it.text })
                }
                reopen(path, client) { state ->
                    state.open(state.chats.first { it.title == "东岸来信" })
                    val chat = state.current
                    assertTrue(state.imageTasks.automatic(chat))
                    assertEquals(2, state.art.list(chat.id, chat.messages.last().id).size)
                    assertFalse(state.imageTasks.busy)
                    assertEquals(2, requests.get())
                    assertEquals(6, calls.size)
                }
            }
        } finally { server.stop(0) }
    }

    @Test
    fun styleExtractionUsesOnlyPicturesAndSendsOnlyTextToTheDrawingService() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = java.util.concurrent.CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val png = portraitPng(null, "画")
        server.createContext("/") { request ->
            val path = request.requestURI.path
            requests.add(path to Json.parseToJsonElement(request.requestBody.readBytes().decodeToString()).jsonObject)
            val body = when (path) {
                "/v1/chat/completions" -> """{"choices":[{"finish_reason":"stop","message":{"content":"<think>分析</think>水彩"}}]}"""
                "/v1/responses" -> """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"水彩"}]}]}"""
                else -> """{"data":[{"b64_json":"${Base64.encode(png)}"}]}"""
            }.encodeToByteArray()
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val state = sampleState()
            val url = "http://127.0.0.1:${server.address.port}/v1"
            state.addImageService(url)
            val log = RequestLog()
            val jobs = ImageTasks(state, this, OpenAIChatClient(log = { log }), {}, ImageApi)
            val card = LibraryImage.Bytes(CharacterExport(Role("card", "角色资料")).png())
            val vision = model.copy(modalities = Modalities(input = setOf(Modality.Text, Modality.Image)))
            assertFailsWith<IllegalStateException> { jobs.readStyle(model, listOf(card)) }
            for (protocol in ServiceProtocol.chatProtocols) {
                state.library.services[vision.serviceId] = ChatService(vision.serviceId, "识图", url, "", protocol = protocol)
                val style = jobs.readStyle(vision, listOf(card, LibraryImage.Bytes(png)))
                assertEquals("水彩", style)
                val (path, payload) = requests.last()
                assertEquals("/v1/${protocol.path}", path)
                val responses = protocol == ServiceProtocol.Responses
                val message = payload.getValue(if (responses) "input" else "messages").jsonArray.single().jsonObject
                val parts = message.getValue("content").jsonArray
                assertEquals(3, parts.size)
                assertContains(parts.first().jsonObject.string("text"), "画风")
                val image = parts[1].jsonObject.getValue("image_url")
                val data = if (responses) image.jsonPrimitive.content else image.jsonObject.string("url")
                assertTrue(data.startsWith("data:image/png;base64,"))
                assertFalse("tEXtchara" in Base64.decode(data.substringAfter(',')).decodeToString())
                val trace = assertNotNull(log.records.value.first().trace)
                assertFalse("base64" in trace.request)
                assertEquals(2, trace.inputs.size)
                jobs.submit(Illustration(1, 2, 0, "灯塔", style = style), emptyList())
                withTimeout(5000) { while (jobs.busy) delay(10) }
                assertEquals("/v1/images/generations", requests.last().first)
                assertEquals(setOf("model", "prompt"), requests.last().second.keys)
                assertEquals("灯塔\n画风：水彩", requests.last().second.string("prompt"))
            }
            assertEquals(4, requests.size)
        } finally { server.stop(0) }
    }

    @Test
    fun manualBatchUsesPreparedPromptsAndRetryReusesOne() = runBlocking {
        val state = sampleState()
        state.addImageService("http://localhost")
        val sent = mutableListOf<String>()
        val jobs = ImageTasks(state, this, client, {}, ImageClient { _, prompt, _ ->
            sent.add(prompt)
            if (sent.size == 1) error("请求失败")
            byteArrayOf(1)
        })
        val item = Illustration(1, 2, 0, "原文", style = "水彩")
        jobs.submit(item, emptyList(), count = 2) { listOf("远景", "近景") to "" }
        withTimeout(5000) { while (jobs.busy) yield() }
        val failed = state.art.list(1, 2).single { it.error.isNotEmpty() }
        val restored = Illustration.read(failed.record())
        assertEquals("远景\n画风：水彩", restored.drawingPrompt)
        assertEquals("远景", restored.copy(style = "").drawingPrompt)
        jobs.submit(restored.copy(style = "油画"), emptyList())
        withTimeout(5000) { while (jobs.busy) yield() }
        assertEquals(listOf("远景\n画风：水彩", "近景\n画风：水彩", "远景\n画风：油画"), sent)
        assertEquals(2, state.art.list(1, 2).size)
    }

    @Test
    fun deletionKeepsRunningAndQueuedDrawingsOnSurvivingMessages() = runBlocking {
        val state = sampleState()
        state.addImageService("http://localhost")
        val shared = listOf(ChatMessage(1, 0, true, "出发"), ChatMessage(2, 1, false, "钟楼"))
        val branch = Branch(1, shared + ChatMessage(3, 2, false, "车站"))
        val chat = state.createChat(Role.Assistant, "", "", listOf(branch, Branch(2, shared)))
        state.chats.add(0, chat)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        val jobs = ImageTasks(state, this, client, {}, ImageClient { _, prompt, _ ->
            sent.add(prompt)
            started.complete(Unit)
            finish.await()
            byteArrayOf(1, 2)
        })
        jobs.submit(Illustration(chat.id, 2, 0, "远景"), emptyList())
        started.await()
        jobs.submit(Illustration(chat.id, 3, 0, "近景"), emptyList())
        assertTrue(state.deleteMessage(chat.messages.first()))
        val clock = chat.messages.first().id
        val station = chat.messages.last().id
        fun picture(id: Int) = state.art.list(chat.id, id).single()
        assertTrue(picture(clock).pending && picture(2).pending && picture(station).pending)
        assertTrue(state.art.list(chat.id, 3).isEmpty())
        finish.complete(Unit)
        withTimeout(5000) { while (jobs.busy) yield() }
        assertEquals(listOf("远景", "近景"), sent)
        assertEquals(picture(2).image, picture(clock).image)
        assertNotEquals(picture(2).id, picture(clock).id)
        assertTrue(picture(clock).image.isNotEmpty() && picture(station).image.isNotEmpty())
        assertTrue(state.art.list(chat.id, 3).isEmpty())
    }

    @Test
    fun queuedAndRunningImagesCanBeCancelledWithoutRetry() = runBlocking {
        val state = sampleState()
        state.addImageService("http://localhost")
        val started = CompletableDeferred<Unit>()
        var runs = 0
        val jobs = ImageTasks(state, this, client, {}, ImageClient { _, _, _ ->
            runs++
            started.complete(Unit)
            awaitCancellation()
        })
        val first = Illustration(1, 2, 0, "一")
        val second = Illustration(1, 2, 0, "二")
        jobs.submit(first, emptyList())
        started.await()
        jobs.submit(second, emptyList())
        yield()
        jobs.cancel(second)
        jobs.cancel(first)
        yield()
        assertTrue(state.art.list(1, 2).isEmpty())
        assertEquals(1, runs)
    }

    @Test
    fun roleReferencesAndSharedLibraryEntriesFollowExplicitChoices() {
        val portrait = LibraryImage.Bytes(byteArrayOf(1))
        val role = Role.Lan.copy(avatar = portrait)
        val picture = LibraryImage.Bytes(byteArrayOf(2))
        assertTrue(ArtReferences().selected(role).isEmpty())
        assertEquals(listOf<LibraryImage>(portrait), ArtReferences(fallback = true).selected(role))
        assertEquals(listOf<LibraryImage>(picture), ArtReferences(listOf(picture), true).selected(role))
        val state = sampleState()
        val library = state.library
        val source = library.preset(0)
        val settings = library.settingsFor(source)
        val entry = PromptText("分镜", "雨")
        val copy = PromptText("分镜副本", entry.text)
        state.updatePreset(source, settings.copy(unusedTexts = settings.unusedTexts + listOf(entry, copy)))
        val a = ArtGroup("A", preset = source.id, text = entry.id)
        val b = a.copy(name = "B")
        val c = a.copy(name = "C", text = copy.id)
        state.art.setRules(listOf(a, b, c))
        assertEquals("A、B", state.art.uses(source.id, entry.id))
        state.updatePreset(source, library.settingsFor(source).editText(entry.copy(text = "雪")))
        assertEquals(listOf("雪", "雪", "雨"), state.art.groups.map { it.instruction(library) })
        state.updatePreset(source, library.settingsFor(source).deleteText(entry))
        assertNull(a.instruction(library))
        assertEquals("雨", c.instruction(library))
    }

    @Test
    fun rolePicturesPersistAsChatAndDefaultWallpapers() = withDatabase { path ->
        val avatar = byteArrayOf(1)
        val reference = byteArrayOf(2)
        reopen(path) { state ->
            val role = Role.Lan.copy(avatar = LibraryImage.Bytes(avatar))
            val refs = ArtReferences(listOf(LibraryImage.Bytes(reference)))
            assertTrue(state.saveCharacter(CharacterDraft(role, artReferences = refs), false))
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            val role = chat.role
            val wall = Wallpaper(null, WallpaperStyle(.65f, EdgeGradient(), EdgeGradient(-1, .3f)))
            val ref = state.art.refs(role.id).pictures.single()
            state.art.setWall(chat, assertNotNull(wall.withRolePicture(role, ref)), true)
            state.art.setWall(chat, assertNotNull(wall.withRolePicture(role, assertNotNull(role.avatar))))
            state.art.setRefs(role.id, ArtReferences())
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            val wall = assertNotNull(state.art.wallpaper(chat))
            assertEquals(WallpaperStyle(.65f, EdgeGradient(), EdgeGradient()), wall.style)
            assertEquals(wall.style, state.art.wallpaper(chat, true)?.style)
            assertContentEquals(avatar, wall.picture?.read())
            assertContentEquals(reference, state.art.wallpaper(chat, true)?.picture?.read())
        }
    }

    @Test
    fun enabledGroupsAttachToBranchAndLeaveConversationUnchanged() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val msg = chat.messages.last()
                val plugin = state.plugins.enableBuiltIn("illustration")
                state.plugins.setOverride(plugin, chat, true)
                state.configureModel(model.item("test"), service, model)
                val art = state.art
                state.addImageService("http://localhost")
                art.setRefs(chat.role.id, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(1)))))
                art.rememberStyle(chat.role.id, ArtUse.Illustration, "油画")
                art.rememberStyle(chat.role.id, ArtUse.Avatar, "素描")
                art.setRules(listOf(ArtGroup("A", interval = 1),
                    ArtGroup("B", judge = true, ratio = ImageRatio.Tall, style = "水彩")))
                val ratios = mutableListOf<ImageRatio>()
                val jobs = ImageTasks(state, this, client, {}, ImageClient { endpoint, _, refs ->
                    assertTrue(refs.isEmpty())
                    ratios.add(endpoint.ratio)
                    byteArrayOf(1)
                })
                jobs.completed(chat, chat.active, msg, null)
                withTimeout(5000) { while (jobs.busy) delay(10) }
                assertTrue(jobs.errors.isEmpty(), jobs.errors.toString())
                val saved = art.list(chat.id, msg.id)
                assertEquals(listOf("A", "B"), saved.map { it.group })
                assertEquals(listOf("画面\n画风：油画", "画面\n画风：水彩"), saved.map { it.drawingPrompt })
                assertEquals(listOf(ImageRatio.Auto, ImageRatio.Tall), ratios)
                assertEquals(msg.text, chat.messages.last().text)
                assertNull(chat.lastRequest)
                art.setWall(chat, Wallpaper(art.image(saved.first().image)), true)
                art.setWall(chat, Wallpaper(null))
                assertNull(art.wallpaper(chat)?.picture)
                art.delete(saved.first())
                assertTrue(chat.editMessage(msg, "改写"))
                assertNotEquals(chat.messages.last().contentRevision, saved.last().revision)
            }
            reopen(path, client) { state ->
                val chat = state.chats.first { it.title == "东岸来信" }
                state.open(chat)
                assertEquals("B", state.art.list(chat.id, chat.messages.last().id).single().group)
                assertContentEquals(byteArrayOf(1), state.art.wallpaper(chat, true)?.picture?.read())
                assertEquals(2, state.art.groups.size)
                assertEquals(ImageRatio.Tall, state.art.groups.last().ratio)
                assertEquals("水彩", state.art.groups.last().style)
                assertEquals("", state.art.groups.first().style)
                assertEquals("油画", state.art.lastStyle(chat.role.id, ArtUse.Illustration))
                assertEquals("素描", state.art.lastStyle(chat.role.id, ArtUse.Avatar))
                assertTrue(!state.imageTasks.busy)
            }
        }
    }
}
