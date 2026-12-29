package io.github.kineks0_0.luminaweave.app.model

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.remote.ImageClient
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.plugins.Galgame
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.app.plugins.request.replyImages
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.exchange.exportJson
import io.github.kineks0_0.luminaweave.data.local.exchange.importBook
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class DecisionTest {
    private val service = ChatService("s", "测试", "http://localhost/v1", "key")
    private val model = ChatModel("chat", "s", "chat", 8192, 1024)
    private val fast = model.copy(id = "fast", modelId = "fast")
    private val judge = model.copy(id = "judge", modelId = "jev-latest",
        modalities = Modalities(output = setOf(Modality.Decisions)))
    private val library = LibraryData().apply {
        services["s"] = service
        for (item in listOf(model, fast, judge)) configs[item.id] = item
        models[1] = model.id
        models[TaskModel.Fast.slot] = fast.id
        models[TaskModel.Decision.slot] = judge.id
    }
    private val task = DecisionTask(buildJsonObject { put("text", "王城") },
        buildJsonObject { put("arrived", yesNo("已到达？")) })
    private val calls = mutableListOf<String>()
    private var answer: suspend (DecisionTask) -> JsonObject = { buildJsonObject {
        for (key in it.questions.keys) putJsonObject(key) { put("noul", 0.8) }
    } }
    private val client = object : ChatClient by ChatCompletions {
        override suspend fun decisions(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject {
            calls.add(model.id)
            return answer(task)
        }
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            calls.add(model.id)
            assertEquals(0, retries)
            onText(when {
                "绘画提示词正文" in parts.last().text -> "画面"
                "JSON 数组" in parts.last().text -> """["画面"]"""
                "仅分析" in parts.last().text -> """<lw-plugin id="luminaweave.memory">{"operations":[{"op":"add","content":"抵达王城"}]}</lw-plugin>"""
                "choice" in parts.first().text && "kind" in parts.first().text -> """{"kind":"a0"}"""
                else -> """{"arrived":true}"""
            })
            return null
        }
    }

    @Test fun routingAndDeadline() = runBlocking {
        suspend fun run(mode: DecisionMode = DecisionMode.auto): DecisionResult? {
            calls.clear()
            return client.decide(library, 1, TaskModel.Plugin, task.copy(mode = mode), timeoutMs = 500)
        }
        assertEquals(0.8, run()?.probabilities?.get("arrived"))
        assertEquals(listOf("judge"), calls)
        answer = { buildJsonObject { putJsonObject("arrived") { put("noul", 0.01) } } }
        assertFalse(assertNotNull(run()).yes("arrived"))
        assertEquals(listOf("judge"), calls)
        answer = { error("请求失败") }
        assertEquals(DecisionMode.llm, run()?.source)
        assertEquals(listOf("judge", "fast"), calls)
        assertNull(run(DecisionMode.decision))
        assertEquals(listOf("judge"), calls)
        assertTrue(assertNotNull(run(DecisionMode.llm)).yes("arrived"))
        assertEquals(listOf("fast"), calls)
        answer = { JsonObject(emptyMap()) }
        assertEquals(DecisionMode.llm, run()?.source)
        assertEquals(listOf("judge", "fast"), calls)
        answer = { awaitCancellation() }
        assertEquals(DecisionMode.llm, run()?.source)
        assertEquals(listOf("judge", "fast"), calls)
        assertNull(withTimeoutOrNull(50) { run() })
        assertEquals(listOf("judge"), calls)
        library.models.remove(TaskModel.Decision.slot)
        assertEquals(DecisionMode.llm, run()?.source)
        assertEquals(listOf("fast"), calls)
        library.models.remove(TaskModel.Fast.slot)
        assertEquals(DecisionMode.llm, run()?.source)
        assertEquals(listOf("chat"), calls)
    }

    @Test fun unsupportedChoiceSkipsDecisionCall() = runBlocking {
        library.services["s"] = ChatService("s", "测试", "http://localhost", "", protocol = ServiceProtocol.SystemOne)
        val many = task.copy(questions = buildJsonObject {
            putJsonObject("kind") {
                put("type", "choice")
                put("instructions", "选择类别")
                putJsonObject("criteria") { repeat(256) { put("a$it", "类别$it") } }
            }
        })
        assertNull(client.decide(library, 1, TaskModel.Plugin, many.copy(mode = DecisionMode.decision)))
        assertEquals(DecisionMode.llm, client.decide(library, 1, TaskModel.Plugin, many)?.source)
        assertEquals(listOf("fast"), calls)
    }

    @Test fun serviceContracts() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = java.util.concurrent.LinkedBlockingQueue<List<String?>>()
        server.createContext("/") { exchange ->
            val input = exchange.requestBody.readBytes().decodeToString()
            seen.add(listOf(exchange.requestURI.path, exchange.requestHeaders.getFirst("authorization"),
                exchange.requestHeaders.getFirst("x-goog-api-key"), input))
            val body = """{"answers":{"arrived":{"noul":0.75},"kind":{"choice":"a"},"level":{"score":1.5}},
                "usage":{"input_tokens":128,"input_tokens_details":{"cached_tokens":64}}}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val questions = task.questions + Json.parseToJsonElement("""
                {"kind":{"type":"choice","instructions":"场景","criteria":{"a":"城市","b":"野外"}},
                 "level":{"type":"score","instructions":"重要性","criteria":["低","中","高"]}}
            """).jsonObject
            for ((protocol, path) in listOf(ServiceProtocol.Decisions to "decisions",
                ServiceProtocol.SystemOne to "systemone", ServiceProtocol.GeminiDecision to "decisions",
                ServiceProtocol.JinaDecision to "decisions", ServiceProtocol.ChatCompletions to "decisions")) {
                val api = ChatService("s", "测试", "http://127.0.0.1:${server.address.port}/v1", "key", protocol = protocol)
                val google = protocol == ServiceProtocol.GeminiDecision
                for ((key, q) in questions) {
                    val current = task.copy(questions = JsonObject(mapOf(key to q)))
                    var trace: RequestTrace? = null
                    val raw = ChatCompletions.withDiagnostics { trace = it }.decisions(api, judge, current)
                    val overview = Json.parseToJsonElement(assertNotNull(trace).overview).jsonObject
                    assertEquals(128, overview.getValue("input").jsonPrimitive.int)
                    assertEquals(64, overview.getValue("cached").jsonPrimitive.int)
                    val value = current.decode(raw, DecisionMode.decision).answers[key]
                    assertEquals(mapOf("arrived" to JsonPrimitive(true), "kind" to JsonPrimitive("a"),
                        "level" to JsonPrimitive(1.5))[key], value)
                    val (url, bearer, token, body) = seen.remove()
                    assertEquals("/v1/$path", url)
                    assertEquals(if (google) null else "Bearer key", bearer)
                    assertEquals(if (google) "key" else null, token)
                    val data = Json.parseToJsonElement(body!!).jsonObject
                    assertEquals(current.questions, data["questions"])
                    if (google) assertEquals(current.state.toString(), data.getValue("input").jsonPrimitive.content)
                    else assertEquals(current.state, data["state"])
                }
            }
        } finally { server.stop(0) }
    }

    @Test fun interruptedBookDecisionDoesNotSuppressTheNormalScan() = runBlocking {
        val entry = WorldEntry("城门", "城门已开", listOf("王城"), rules = EntryRules(aiCondition = "已到达"))
        val input = PromptInput(turn = "进入王城", books = listOf(WorldBook("city", "城市", listOf(entry))), scan = ScanOptions(chat = 1))
        val plan = PromptPlan(input, listOf(ChatComponents.worldBooks))
        val answers = mutableMapOf<String, Boolean>()
        val respond = answer
        answer = { awaitCancellation() }
        launch(start = CoroutineStart.UNDISPATCHED) { client.decideBooks(plan, library, answers) }.cancelAndJoin()
        assertTrue(answers.isEmpty())
        answer = respond
        val hits = client.decideBooks(plan, library, answers)
        assertEquals(1, hits.size)
        assertEquals(hits, client.decideBooks(plan, library, answers))
        assertEquals(listOf("judge", "judge"), calls)
    }

    @Test fun worldBookPrefilterAndRoundTrip() = runBlocking {
        val ai = WorldEntry("王城", "城内设定", rules = EntryRules(aiCondition = "已经进入王城"))
        val keyed = ai.copy(title = "城门", keys = listOf("王城"))
        val entries = listOf(ai, keyed, ai.copy(title = "停用", enabled = false))
        val book = importBook(WorldBook("city", "城市", entries).exportJson())
        assertEquals(ai.rules.aiCondition, book.entries.first().rules.aiCondition)
        assertNull(book.entries.first().unsupported)
        assertNull(EntryDraft(ai).issue)
        assertEquals(EntryIssue.AI, EntryDraft(ai.copy(rules = EntryRules(aiCondition = ""))).issue)
        suspend fun scan(text: String, selected: List<WorldEntry> = book.entries): Int {
            val input = PromptInput(turn = text, books = listOf(book.copy(entries = selected)), scan = ScanOptions(chat = 1))
            val plan = PromptPlan(input, listOf(ChatComponents.worldBooks))
            assertTrue(plan.compose().parts.isEmpty())
            val hits = client.decideBooks(plan, library)
            return ChatComponents.worldBooks.evaluate(input.copy(scan = input.scan.copy(aiHits = hits))).parts.size
        }
        assertEquals(0, scan("进入王都", listOf(keyed)))
        assertTrue(calls.isEmpty())
        assertEquals(1, scan("进入王都"))
        assertEquals(2, scan("进入王城"))
        assertEquals(2, calls.size)
        answer = { t -> buildJsonObject { for (key in t.questions.keys) putJsonObject(key) { put("noul", 0.1) } } }
        assertEquals(0, scan("明天去王城"))
    }

    @Test fun pluginDecisionPermissionAndAsyncResult() = withDatabase { path ->
        val plugin = PluginPackage("""{"id":"trip","name":"游记","sdk":1,"entry":"main.js","version":"1",
            "declarations":[{"name":"reply.completed","purpose":"回复"},{"name":"model.decide","purpose":"判断"},
            {"name":"extension.write","purpose":"记录"}]}""", """
            host.onReplyCompleted(event => {
                if (event.text !== undefined) throw Error("不可读正文")
                host.decide({state:{floor:event.floor},questions:{arrived:{type:"noul",instructions:"到了吗"}}})
            })
            host.onDecisionResult(r => ({title:r.answers.arrived ? "抵达" : "途中"}))
        """)
        suspend fun submit(p: PluginPackage) = p.replyImages(3, "正文", 1, emptyList(), emptyList()).decisions.entries.single()
        assertFails { submit(plugin.copy(manifest = plugin.manifest.replace("model.decide", "other"))) }
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                state.configureModels(service, listOf(model, judge).map { it.item("") to it }, model.id)
                state.selectTaskModel(TaskModel.Decision.slot, judge.id)
                state.plugins.install(plugin)
                suspend fun complete() {
                    state.imageTasks.completed(chat, chat.active, chat.messages.last(), null)
                    withTimeout(5500) { while (state.imageTasks.busy) delay(10) }
                    assertTrue(state.imageTasks.errors.isEmpty(), state.imageTasks.errors.toString())
                }
                complete()
                assertTrue(calls.isEmpty())
                state.plugins.enable(plugin, true)
                state.plugins.setOverride(plugin, chat, true)
                val original = answer
                answer = { delay(2100); original(it) }
                complete()
                assertEquals(listOf("judge"), calls)
                assertEquals("抵达", chat.messages.last().extension(plugin.owner))
                state.plugins.enable(plugin, false)
                complete()
                assertEquals(listOf("judge"), calls)
            }
        }
    }

    @Test fun chatTitlePredictionAndPlotChooseTheirOwnModels() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            val selected = mutableListOf<String>()
            val api = object : ChatClient by client {
                override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                    retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                    onReasoning: ((String) -> Unit)?): Int? {
                    selected.add(model.id)
                    onSent()
                    onText("前往王城")
                    return null
                }
            }
            reopen(path, api) { state ->
                state.start(Role.Assistant)
                val chat = state.current
                state.plugins.native.select(chat.id, "off")
                state.configureModels(service, listOf(model, fast).map { it.item("") to it }, model.id)
                state.selectTaskModel(TaskModel.Fast.slot, fast.id)
                chat.draft = "出发"
                chat.send(this)
                withTimeout(5000) { while (chat.busy || selected.size < 2) delay(10) }
                assertEquals(listOf("chat", "fast"), selected)
                chat.predict("好", this, true)
                assertEquals(listOf("chat", "fast", "fast"), selected)
                state.selectPredictionModel(model.id)
                chat.predict("继续", this, true)
                assertEquals("chat", selected.last())
                val plugin = state.plugins.enableBuiltIn("visual-novel")
                state.plugins.setOverride(plugin, chat, true)
                state.plugins.select(chat, SelectedView(plugin, ViewSlot.Chat))
                val host = state.plugins.native
                host.storage(Galgame.id).put("mode:${chat.preset.id}", "Independent")
                val plan = host.plan(chat, chat.active, chat.messages, "出发", chat.preset.id)
                assertEquals(fast, plan.fields.first { it.plugin.id == Galgame.id }.model)
            }
        }
    }

    @Test fun memoryAndIllustrationFollowTheDecision() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val image = model.copy(id = "image", modalities = Modalities(output = setOf(Modality.Image)))
                state.configureModels(service, listOf(model, fast, judge, image).map { it.item("") to it }, model.id)
                state.selectTaskModel(TaskModel.Fast.slot, fast.id)
                state.selectTaskModel(TaskModel.Decision.slot, judge.id)
                val host = state.plugins.native
                val art = state.plugins.enableBuiltIn("illustration")
                state.plugins.setOverride(art, chat, true)
                state.art.setRules(listOf(ArtGroup("王城", judge = true)))
                var images = 0
                val jobs = ImageTasks(state, this, client, {}, ImageClient { _, _, _ -> images++; byteArrayOf(1) })
                val messages = chat.messages.toList()
                val plan = host.plan(chat, chat.active, messages, "出发", chat.preset.id)
                assertTrue(plan.fields.any { it.separateJudge })
                val yes = answer
                for (accept in listOf(false, true)) {
                    calls.clear()
                    var extraction: JsonElement? = null
                    answer = { t ->
                        t.questions["extract"]?.let { extraction = it }
                        if (accept) yes(t) else buildJsonObject {
                            for (key in t.questions.keys) putJsonObject(key) { put("noul", 0.1) }
                        }
                    }
                    host.completed(chat, chat.active, messages, plan, emptyMap(), client)
                    jobs.completed(chat, chat.active, messages.last(), null)
                    withTimeout(5000) {
                        while (jobs.busy || calls.count { it == "judge" } < 2 ||
                            accept && host.log(chat).at(chat.messages).isEmpty()) delay(10)
                    }
                    assertTrue(jobs.errors.isEmpty(), jobs.errors.toString())
                    assertEquals(2, calls.count { it == "judge" })
                    assertEquals(yesNo(LongTermMemory.decision.instruction), extraction)
                    assertEquals(if (accept) 2 else 0, calls.count { it == "fast" })
                    assertEquals(if (accept) 1 else 0, images)
                }
            }
        }
    }

    @Test fun modelSelectionPersistsAndRestores() = withDatabase { path ->
        val output = ByteArrayOutputStream()
        reopen(path) { state ->
            for (m in listOf(model, fast, judge)) state.configureModel(m.item(""), service, m)
            state.selectTaskModel(TaskModel.Fast.slot, fast.id)
            state.selectTaskModel(TaskModel.Decision.slot, judge.id)
            state.selectTaskModel(TaskModel.Fast.slot, judge.id)
            state.selectSummaryModel(model.id)
        }
        reopen(path) { state ->
            assertEquals(model, state.current.memory.model)
            state.selectSummaryModel(null)
            assertEquals(fast, state.current.memory.model)
            assertNull(state.library.textModel(judge.id))
            assertTrue(state.exportData(state.backupOptions().filterKeys { it == BackupGroup.Models }, output))
        }
        val backup = DataBackup { output.toByteArray().inputStream() }
        val restored = ChatStore("$path-copy")
        try {
            val lib = assertNotNull(backup.restore(restored, backup.options)).second.library
            assertEquals(judge.id, lib.models[TaskModel.Decision.slot])
            assertEquals(fast, lib.fastModel(1))
        } finally { restored.close().join() }
    }

    private suspend fun recursive(vararg entries: WorldEntry): List<String> {
        val input = PromptInput(turn = "王都到了", books = listOf(WorldBook("b", "城市", entries.toList())),
            scan = ScanOptions(chat = 1, recursion = 1))
        val plan = PromptPlan(input, listOf(ChatComponents.worldBooks))
        val hits = client.decideBooks(plan, library)
        return ChatComponents.worldBooks.evaluate(input.copy(scan = input.scan.copy(aiHits = hits))).parts.map { it.text }
    }

    @Test fun recursivePaidOnlyOnce() = runBlocking {
        val city = WorldEntry("王城", "王城设定", rules = EntryRules(aiCondition = "已到达"))
        val base = WorldEntry("常驻", "天气晴朗", constant = true)
        val output = recursive(city, base)
        assertTrue("王城设定" in output)
        assertEquals(listOf("judge"), calls)
    }

    @Test fun recursivePrefilterAfterAiHit() = runBlocking {
        val city = WorldEntry("王城", "城门已开", rules = EntryRules(aiCondition = "已到达"))
        val gate = WorldEntry("守卫", "守卫设定", listOf("城门"), rules = EntryRules(aiCondition = "允许通行"))
        val output = recursive(city, gate)
        assertEquals(listOf("城门已开", "守卫设定"), output)
        assertEquals(listOf("judge", "judge"), calls)
    }

    @Test fun separateAccountsDoNotShareSnapshots() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            val sent = mutableListOf<Pair<String, List<PromptPart>>>()
            val api = object : ChatClient by client {
                override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                    retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                    onReasoning: ((String) -> Unit)?): Int? {
                    sent.add(service.id to parts)
                    onSent()
                    onText("角色站在城门前")
                    return null
                }
            }
            reopen(path, api) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val other = ChatService("other", "另一个账户", service.url, "other-key")
                val fastConfig = model.copy(id = "other-model", serviceId = other.id)
                state.configureModel(fastConfig.item(""), other, fastConfig)
                state.configureModel(model.item(""), service, model)
                state.selectTaskModel(TaskModel.Fast.slot, fastConfig.id)
                chat.draft = "不应带入绘图的聊天输入"
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertNotNull(chat.lastRequest)
                val reply = chat.messages.last()
                state.imageTasks.composeForChat(chat, reply, ArtGroup(), reply.text)
                assertEquals("s", sent.first().first)
                assertEquals("other", sent.last().first)
                assertFalse(sent.last().second.any { "不应带入绘图的聊天输入" in it.text })
                state.selectTaskModel(TaskModel.Fast.slot, null)
                state.imageTasks.composeForChat(chat, reply, ArtGroup(), reply.text)
                assertTrue(sent.last().second.any { "不应带入绘图的聊天输入" in it.text })
            }
        }
    }
}
