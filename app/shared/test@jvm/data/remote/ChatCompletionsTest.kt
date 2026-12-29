package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.Nan
import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.LiveGeneration
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.DiagnosticsOwner
import io.github.kineks0_0.luminaweave.domain.chat.generateTitle
import io.github.kineks0_0.luminaweave.domain.chat.reasoning
import io.github.kineks0_0.luminaweave.domain.llm.Thinking
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.MvuFormat
import io.github.kineks0_0.luminaweave.domain.llm.RequestPart
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.llm.AgentRequest
import io.github.kineks0_0.luminaweave.domain.llm.AgentTool
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.tokenResource
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.llm.serviceUrl
import io.github.kineks0_0.luminaweave.domain.prompt.PresetModule
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.domain.prompt.LocalPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import io.github.kineks0_0.luminaweave.domain.prompt.CompressionPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptBlock
import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.prompt.PromptText
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class ChatCompletionsTest {
    @Test
    fun urlsAndModelSpecificCounts() {
        assertEquals("https://example.org/v1", serviceUrl("https://example.org"))
        assertEquals("https://example.org/p/v1", serviceUrl("https://example.org/p/v1/chat/completions/"))
        assertEquals("https://example.org/p/v1", serviceUrl("https://example.org/p/v1/responses/"))
        assertNull(serviceUrl("https://user:secret@example.org/v1"))
        assertNull(serviceUrl("https://example.org/v1?key=value"))
        assertNull(serviceUrl("http://example.org/v1"))
        val parts = listOf(PromptPart("system", "你是港城的信使阿岚。"), PromptPart("user", "你在哪里？"),
            PromptPart("assistant", "我在码头。"), PromptPart("user", "去哪里？"))
        assertEquals("o200k_base", tokenResource("openai/gpt-4o-mini")?.id)
        assertEquals("cl100k_base", tokenResource("gpt-4")?.id)
        assertEquals("deepseek-v4", tokenResource("deepseek-flash")?.id)
        assertEquals("qwen3.5", tokenResource("Qwen/Qwen3.5-9B")?.id)
        assertEquals("qwen3", tokenResource("custom", "qwen3")?.id)
        assertNull(tokenResource("gpt-4", "estimate"))
        assertNull(tokenResource("DeepSeek-R1-Distill-Qwen-7B"))
        assertEquals(countInput("custom", parts), countInput("gpt-4o", parts))
        assertNull(countInput("gpt-4", parts).encoding)
        assertNull(countInput("custom", parts).encoding)
    }

    private val calls = CopyOnWriteArrayList<JsonObject>()
    private val titleCalls = CopyOnWriteArrayList<JsonObject>()
    private val auth = CopyOnWriteArrayList<String>()
    private val modelQueries = CopyOnWriteArrayList<String?>()

    private fun localServer(
        prefix: String = "/proxy/v1",
        test: suspend CoroutineScope.(ChatService, ChatModel) -> Unit
    ) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("$prefix/models") { exchange ->
            modelQueries.add(exchange.requestURI.query)
            val body = """{"data":[{"id":"test","context_length":12345},{"id":"other","max_tokens":500},
                {"id":"hosted","context_length":128000,"max_input_tokens":44000,
                "top_provider":{"context_length":64000,"max_completion_tokens":8192},
                "architecture":{"input_modalities":["text","image"],"output_modalities":["image","audio"]}},
                {"id":"deepseek-flash","context_window":1048576,"max_output_tokens":393216,
                "effort":{"supported_levels":["low","high","max"],"default_level":"high"}}]}"""
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("$prefix/chat/completions") { exchange ->
            val body = Json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
            val messages = body.getValue("messages").jsonArray
            val isTitle = messages.first().jsonObject.getValue("content").jsonPrimitive.content.startsWith("为这段对话拟")
            if (isTitle) titleCalls.add(body) else {
                calls.add(body)
                auth.add(exchange.requestHeaders.getFirst("Authorization").orEmpty())
            }
            val prompt = messages.last().jsonObject.getValue("content").jsonPrimitive.content
            val status = when {
                isTitle && "标题失败" in prompt -> 503
                prompt == "retry" && calls.size == 1 -> 503
                prompt == "admission" && calls.size == 1 || prompt == "limited" -> 429
                prompt == "auth" -> 401
                prompt == "balance" -> 402
                prompt == "overflow" -> 400
                else -> 200
            }
            exchange.responseHeaders.add("Content-Type", if (status == 200) "text/event-stream" else "application/json")
            if (status == 429) exchange.responseHeaders.add("Retry-After", "1")
            exchange.sendResponseHeaders(status, 0)
            exchange.responseBody.bufferedWriter().use { out ->
                if (status == 429 && prompt == "admission") {
                    out.write("""{"error":{"metadata":{"limit_source":"openrouter_admission_control"}}}""")
                } else if (status != 200) {
                    val code = if (status == 400) "context_length_exceeded" else "fixture-secret"
                    out.write("""{"error":{"code":"$code"}}""")
                } else {
                    val modelId = body.getValue("model").jsonPrimitive.content
                    fun frame(delta: String, reason: String = "null", usage: String = "") {
                        val choice = """{"index":0,"delta":$delta,"finish_reason":$reason}"""
                        out.write("""data: {"id":"1","created":1,"model":"$modelId","object":"chat.completion.chunk","choices":[$choice]$usage}""")
                        out.write("\n\n")
                        out.flush()
                    }
                    if (prompt == "流错误") {
                        out.write("""data: {"error":{"message":"服务维护 fixture-secret"}}""" + "\n\n")
                        return@use
                    }
                    if (prompt in listOf("仅思考", "思考截断", "拦截", "空白")) {
                        if (prompt.startsWith("仅") || prompt == "思考截断") frame("""{"reasoning_content":"推理"}""")
                        val reason = when (prompt) {
                            "拦截" -> "content_filter"
                            "思考截断" -> "length"
                            else -> "stop"
                        }
                        frame("""{"content":"  "}""", JsonPrimitive(reason).toString())
                        out.write("data: [DONE]\n\n")
                        return@use
                    }
                    if (prompt == "deepseek") frame("""{"role":"assistant","reasoning_content":"思考"}""")
                    if (prompt == "reported") frame("{}", usage = ""","reasoning_effort":"low","usage":{"prompt_tokens":21,"prompt_tokens_details":{"cached_tokens":9},"completion_tokens":12,"completion_tokens_details":{"reasoning_tokens":6}}""")
                    if (prompt == "relay") {
                        frame("""{"reasoning_content":null,"reasoning":"第一步","reasoning_details":[{"text":"第一步"}]}""")
                        frame("""{"reasoning_details":[{"type":"reasoning.text","text":"第二步"},{"type":"reasoning.encrypted","data":"密文"}]}""")
                        frame("""{"reasoning_details":[{"type":"reasoning.summary","summary":"摘要"}]}""")
                        frame("""{"reasoning_content":"结束","reasoning":"结束"}""")
                    }
                    if (prompt == "retry-thinking") {
                        if (calls.size == 1) {
                            frame("""{"reasoning_content":"待丢弃"}""")
                            return@use
                        }
                        frame("""{"reasoning_content":"本次思考"}""")
                    }
                    if (prompt == "partial") frame("""{"reasoning_content":"中断前的思考"}""")
                    frame("""{"content":"第一段"}""")
                    if (prompt == "cancel") Thread.sleep(400)
                    if (prompt != "partial") {
                        if (prompt == "截断测试") frame("{}", "\"length\"")
                        else if (prompt == "deepseek") {
                            frame("""{"content":"第二段"}""")
                            frame("{}", "\"stop\"", ""","usage":{"prompt_tokens":10,"completion_tokens":4,"total_tokens":14}""")
                        } else frame("""{"content":"第二段"}""", "\"stop\"")
                        out.write("data: [DONE]\n\n")
                    }
                }
            }
        }
        server.createContext("$prefix/responses") { exchange ->
            val body = Json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
            calls.add(body)
            auth.add(exchange.requestHeaders.getFirst("Authorization").orEmpty())
            val input = body.getValue("input").jsonArray.last().toString()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter().use { out ->
                fun event(type: String, payload: String) {
                    out.write("event: $type\ndata: {\"type\":\"$type\",$payload}\n\n")
                    out.flush()
                }
                fun delta(n: Int, text: String) = event("response.output_text.delta",
                    """"sequence_number":$n,"output_index":0,"content_index":0,"item_id":"msg_1","delta":"$text"""")
                if ("流错误" in input) {
                    event("response.failed", """"response":{"error":{"message":"服务维护 fixture-secret"}}""")
                    return@use
                }
                if ("流式摘要" in input) {
                    event("response.reasoning_summary_text.delta",
                        """"sequence_number":0,"item_id":"rs_1","output_index":0,"summary_index":0,"delta":"模型摘要"""")
                    event("response.output_item.done",
                        """"sequence_number":1,"output_index":0,"item":{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"模型摘要"}]}""")
                }
                delta(1, "第一段")
                if ("尾部摘要" in input) {
                    event("response.output_item.done",
                        """"sequence_number":2,"output_index":1,"item":{"type":"reasoning","id":"rs_2","summary":[{"type":"summary_text","text":"补充摘要"}]}""")
                }
                if ("cancel" in input) Thread.sleep(400)
                if ("截断测试" in input) {
                    event("response.incomplete", """"sequence_number":2,"response":{"id":"resp_1","model":"test","created_at":1,"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[],"parallel_tool_calls":false,"text":{}}""")
                } else if ("partial" !in input) {
                    delta(2, "第二段")
                    val echo = body["reasoning"]?.let { """"reasoning":$it,""" }.orEmpty()
                    event("response.completed", """"sequence_number":3,"response":{$echo"id":"resp_1","model":"test","created_at":1,"status":"completed","output":[],"parallel_tool_calls":false,"text":{},"usage":{"input_tokens":19,"input_tokens_details":{"cached_tokens":0},"output_tokens":4,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":23}}""")
                }
            }
        }
        server.start()
        try {
            val service = ChatService("local", "本地", "http://127.0.0.1:${server.address.port}$prefix", "fixture-secret")
            withTimeout(15000) { test(service, ChatModel("one", service.id, "test", 8000, 1024)) }
        } finally {
            server.stop(0)
        }
    }

    private suspend fun Conversation.submit(scope: CoroutineScope, input: String) {
        draft = input
        send(scope)
        while (checkingBudget || generating) delay(10)
    }

    @Test
    fun generationParametersReachBothStreamingAndStructuredRequests() = localServer { local, config ->
        val fields = Json.parseToJsonElement("""{"temperature":0,"top_p":0.95,"frequency_penalty":-0.5,
            "presence_penalty":1,"top_k":40,"provider":{"order":["a"],"allow_fallbacks":false}}""").jsonObject
        val model = config.copy(generation = fields)
        for (protocol in ServiceProtocol.chatProtocols) {
            val service = ChatService(local.id, local.name, local.url, local.key, protocol = protocol)
            val parts = listOf(PromptPart("user", "测试"))
            ChatCompletions.stream(service, model, parts, 0, {}, {})
            val structured = mvuRequest(service, model, parts, MvuFormat.Tool)
            val empty = JsonObject(emptyMap())
            val agent = agentRequest(service, model, AgentRequest(AgentTool("lookup", "查询", empty), empty))
            for (body in listOf(calls.last(), structured, agent)) {
                for ((key, value) in fields) {
                    if (protocol == ServiceProtocol.Responses && key.endsWith("_penalty")) assertFalse(key in body)
                    else assertEquals(value, body[key], "$protocol / $key")
                }
                assertEquals(JsonPrimitive(model.modelId), body["model"])
            }
            ChatCompletions.stream(service, config, parts, 0, {}, {})
            assertTrue(calls.last().keys.intersect(fields.keys).isEmpty())
        }
    }

    @Test
    fun openRouterRetriesOnlyAdmissionTimeoutWithinConfiguredLimit() = localServer { local, config ->
        val service = ChatService(local.id, local.name, local.url, local.key, preset = ServicePreset.OpenRouter)
        suspend fun send(text: String) {
            ChatCompletions.stream(service, config, listOf(PromptPart("user", text)), 1, {}, {})
        }
        send("admission")
        assertEquals(2, calls.size)
        assertContains(assertFailsWith<ChatFailure> { send("limited") }.hint, "频繁")
        assertEquals(3, calls.size)
    }

    @Test
    fun emptyRepliesAndStreamErrorsKeepTheirCauseWithoutEmittingBlankText() = localServer { local, config ->
        suspend fun failure(prompt: String, service: ChatService = local): String {
            return assertFailsWith<ChatFailure> {
                ChatCompletions.stream(service, config, listOf(PromptPart("user", prompt)), 0, {}, { fail(it) })
            }.hint
        }
        assertContains(failure("仅思考"), "仅返回思考")
        assertContains(failure("思考截断"), "最大输出")
        assertContains(failure("拦截"), "拦截")
        assertContains(failure("空白"), "未返回正文")
        for (protocol in ServiceProtocol.chatProtocols) {
            val service = ChatService(local.id, local.name, local.url, local.key, protocol = protocol)
            val hint = failure("流错误", service)
            assertContains(hint, "服务维护")
            assertFalse(local.key in hint)
        }
    }

    @Test
    fun truncatedSummaryKeepsPreviousVersionAndPendingTurn() = localServer { local, config ->
        for (protocol in ServiceProtocol.chatProtocols) {
            val service = ChatService(local.id, local.name, local.url, local.key, protocol = protocol)
            val state = AppState(false)
            val chat = state.current
            chat.rename("压缩测试")
            state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
            chat.submit(this, "第一轮")
            chat.compress(this, 0)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            val previous = assertNotNull(chat.summary)
            chat.submit(this, "第二轮")
            val snapshot = chat.lastRequest
            val preset = chat.preset
            val settings = preset.defaults.copy(historyLimit = 2, keepRecent = 0)
            state.updatePreset(preset, settings.copy(compression = CompressionPreset(
                blocks = listOf(PromptBlock(BlockType.Main, text = "截断测试")))))
            val before = calls.size
            chat.submit(this, "保留草稿")
            assertEquals(before + 1, calls.size)
            assertEquals("保留草稿", chat.draft)
            assertEquals(snapshot, chat.lastRequest)
            assertEquals(previous, chat.active.summaries.single())
            assertEquals(2, chat.draftPlan.input.history.size)
            val error = assertNotNull(chat.active.compression?.error)
            assertContains(error, "最大输出")
            state.updatePreset(preset, settings)
            chat.memory.retry(this, chat.active, useChat = false)
            chat.active.compression?.result?.await()
            assertEquals(4, chat.summary?.covered)
            assertEquals("保留草稿", chat.draft)
            assertEquals(snapshot, chat.lastRequest)
            chat.submit(this, "截断测试")
            assertEquals("第一段", chat.messages.last().text)
            assertTrue(chat.messages.last().interrupted)
        }
    }

    @Test
    fun responsesStreamsOnlyCurrentBranchAndCompresses() = localServer { local, config ->
        val service = ChatService(local.id, local.name, local.url, local.key, protocol = ServiceProtocol.Responses)
        val state = AppState(false)
        val chat = state.current
        chat.rename("分支")
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        chat.submit(this, "码头")
        assertEquals(listOf("码头", "第一段第二段"), chat.messages.map { it.text }, chat.active.error)
        assertFalse(chat.messages.last().interrupted)
        assertEquals("Bearer fixture-secret", auth.single())
        val body = calls.single()
        assertEquals(1024, body.getValue("max_output_tokens").jsonPrimitive.int)
        assertEquals(false, body.getValue("store").jsonPrimitive.boolean)
        assertTrue(body.getValue("stream").jsonPrimitive.boolean)
        assertEquals(service.endpoint, chat.lastRequest?.scope?.endpoint)
        chat.submit(this, "旧剧情")
        chat.select(chat.active, chat.messages[1].id)
        chat.submit(this, "新剧情")
        val fork = calls.last().toString()
        val snapshot = assertNotNull(chat.lastRequest)
        val protocol = assertNotNull(ServiceProtocol.forEndpoint(snapshot.scope?.endpoint))
        val input = calls.last().getValue("input").jsonArray.map { it.jsonObject }
        assertEquals(listOf("developer", "developer", "user", "assistant", "developer", "user"), input.map { it.getValue("role").jsonPrimitive.content })
        assertEquals(snapshot.parts.modelMessages().map { protocol.inputRole(it.role) }, input.map { it.getValue("role").jsonPrimitive.content })
        assertEquals(snapshot.parts.modelMessages().map { it.text }, input.map {
            it.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
        })
        assertContains(fork, "新剧情")
        assertFalse("旧剧情" in fork)
        assertFalse("previous_response_id" in fork)
        chat.compress(this, 0)
        chat.active.backgroundCheck?.join()
        chat.active.compression?.result?.await()
        assertEquals("第一段第二段", chat.summary?.text, chat.active.compression?.error)
        assertEquals(4, calls.size)
        assertTrue(calls.all { "input" in it && "messages" !in it })
    }

    @Test
    fun responsesKeepsStoppedAndInterruptedStreamsSeparate() = localServer { local, config ->
        val service = ChatService(local.id, local.name, local.url, local.key, protocol = ServiceProtocol.Responses)
        val state = AppState(false)
        val chat = state.current
        chat.rename("流式回复")
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        chat.submit(this, "partial")
        assertEquals("第一段", chat.messages.last().text)
        assertTrue(chat.messages.last().interrupted)
        assertEquals(1, calls.size)
        chat.draft = "cancel"
        chat.send(this)
        while (chat.messages.size < 4) delay(10)
        chat.stop()
        delay(500)
        assertEquals("第一段", chat.messages.last().text)
        assertFalse(chat.messages.last().interrupted)
        assertEquals(2, calls.size)
    }

    @Test
    fun providerSpecificLimitsAndModalities() = localServer { service, _ ->
        val model = ChatCompletions.models(service).single { it.id == "hosted" }
        assertEquals(64000, model.capacity)
        assertEquals(44000, model.maxInput)
        assertEquals(8192, model.outputLimit)
        assertTrue(model.modalities.edit)
        assertFalse(model.modalities.chat)
        assertContains(model.modalities.output, Modality.Audio)
    }

    @Test
    fun siliconFlowSitesRequestOnlyChatModels() = localServer { local, _ ->
        for ((preset, site) in listOf(ServicePreset.SiliconFlowCN to "cn", ServicePreset.SiliconFlowGlobal to "com")) {
            val service = preset.newService()
            assertEquals("https://api.siliconflow.$site/v1/chat/completions", service.endpoint)
            assertEquals(preset, service.preset)
            assertTrue(service.needsKey)
            val connection = ChatService(local.id, service.name, local.url, local.key, preset = preset)
            assertNull(connection.balance)
            ChatCompletions.models(connection)
        }
        ChatCompletions.models(local)
        assertEquals(listOf("sub_type=chat", "sub_type=chat", null), modelQueries.toList())
    }

    @Test
    fun deepSeekUsesOfficialEndpointsAndRequiresKey() {
        val preset = ServicePreset.DeepSeek
        val base = "https://api.deepseek.com"
        assertEquals(base, serviceUrl(base))
        assertEquals(base, serviceUrl("$base/chat/completions/"))
        assertEquals(preset, ChatService("ds", "DeepSeek", base, "").preset)
        assertTrue(ChatService("ds", "DeepSeek", base, "").needsKey)
        assertEquals(preset, ServicePreset.forUrl("$base/v1"))
        assertNull(ServicePreset.forUrl("https://api.deepseek.com.example.org/v1"))
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), preset.models.map { it.id })
        assertNull(countInput(preset.models.first().id, listOf(PromptPart("user", "你好"))).encoding)
    }

    @Test
    fun deepSeekSeparatesThinkingFromTextAndCustomServiceParameters() = localServer(prefix = "") { local, config ->
        val preset = ServicePreset.DeepSeek
        val service = ChatService(local.id, preset.name, local.url, local.key, preset = preset)
        val flash = ChatCompletions.models(service).single { it.id == "deepseek-flash" }
        assertEquals(1_048_576, flash.capacity)
        assertEquals(393_216, flash.outputLimit)
        assertEquals(listOf(Effort.None, Effort.Low, Effort.High, Effort.Max), flash.effort?.levels)
        val state = AppState(false)
        val model = config.copy(modelId = flash.id, maxOutput = 256, thinking = flash.initialThinking(),
            generation = buildJsonObject { put("temperature", 0.9) })
        val item = LibraryItem(model.id, Kind.Model, "日常对话")
        state.configureModel(item, service, model)
        assertEquals("日常对话 · ${service.name}", state.modelName)
        state.current.submit(this, "deepseek")
        val request = calls.single()
        assertEquals("Bearer fixture-secret", auth.single())
        assertEquals(flash.id, request.getValue("model").jsonPrimitive.content)
        assertEquals(JsonPrimitive(0.9), request["temperature"])
        assertTrue(request.getValue("stream").jsonPrimitive.boolean)
        assertEquals(256, request.getValue("max_tokens").jsonPrimitive.int)
        assertFalse("max_completion_tokens" in request)
        assertEquals("enabled", request.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("high", request.getValue("reasoning_effort").jsonPrimitive.content)
        assertEquals("思考", state.current.messages.last().reasoning()?.text)
        assertEquals("第一段第二段", state.current.messages.last().text)
        assertFalse(state.current.messages.last().interrupted)
        state.current.submit(this, "balance")
        assertEquals(2, calls.size)
        assertEquals("服务账户余额不足", state.current.active.error)
        state.setChatEffort(model.id, Effort.None)
        state.current.submit(this, "off")
        assertEquals("disabled", calls.last().getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertFalse("reasoning_effort" in calls.last())
        state.configureModel(item, local, model)
        state.current.submit(this, "continue")
        assertEquals(256, calls.last().getValue("max_completion_tokens").jsonPrimitive.int)
        assertFalse("thinking" in calls.last())
        assertFalse("思考" in calls.last().toString())
    }

    @Test
    fun retryAndInterruptionKeepOnlyTheCorrespondingThoughts() = localServer { service, config ->
        val state = AppState(false)
        val settings = Thinking(manual = listOf(Effort.None, Effort.Auto, Effort.High))
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config.copy(thinking = settings))
        val chat = state.current
        chat.rename("思考示例")
        state.retryCount(1)
        chat.submit(this, "retry-thinking")
        assertEquals(2, calls.size)
        assertTrue(calls.all { it["reasoning_effort"]?.jsonPrimitive?.content == "auto" })
        val original = chat.messages.last()
        assertEquals("本次思考", original.reasoning()?.text)
        chat.submit(this, "partial")
        assertTrue(chat.messages.last().interrupted)
        assertEquals("中断前的思考", chat.messages.last().reasoning()?.text)
        state.setChatEffort(config.id, Effort.None)
        chat.regenerate(this, original)
        while (chat.busy) delay(5)
        assertEquals("none", calls.last()["reasoning_effort"]?.jsonPrimitive?.content)
        assertNull(chat.messages.last().reasoning())
        assertEquals("本次思考", chat.branches.first().messages.first { it.id == original.id }.reasoning()?.text)
    }

    @Test
    fun titleUsesIndependentEffortAndBudget() = localServer { service, config ->
        val settings = Thinking(manual = listOf(Effort.High), chat = Effort.High)
        assertEquals("首行", ChatCompletions.generateTitle(service, config.copy(thinking = settings), "首行\n原文", "回复"))
        assertTrue(titleCalls.isEmpty())
        val available = settings.copy(manual = listOf(Effort.None, Effort.High))
        val model = config.copy(thinking = available, generation = buildJsonObject { put("temperature", 0) })
        ChatCompletions.generateTitle(service, model, "首行", "回复")
        assertEquals(JsonPrimitive(0), titleCalls.last()["temperature"])
        assertEquals("none", titleCalls.last()["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(64, titleCalls.last()["max_completion_tokens"]?.jsonPrimitive?.int)
        ChatCompletions.generateTitle(service, config.copy(thinking = available.copy(title = Effort.High)), "首行", "回复")
        assertEquals("high", titleCalls.last()["reasoning_effort"]?.jsonPrimitive?.content)
        assertEquals(config.maxOutput, titleCalls.last()["max_completion_tokens"]?.jsonPrimitive?.int)
    }

    @Test
    fun relayReasoningIsShownOnceAndKeptOutOfHistory() = localServer { service, config ->
        val state = AppState(false)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service,
            config.copy(thinking = Thinking(enabled = true)))
        state.current.rename("测试")
        state.changeDeveloperMode(true)
        state.current.submit(this, "relay")
        val reply = state.current.messages.last()
        val details = Json.parseToJsonElement(assertNotNull(reply.extension(DiagnosticsOwner))).jsonObject
        val trace = assertNotNull(state.current.requestLog()!![state.current.id, reply.id])
        assertEquals(calls.last(), Json.parseToJsonElement(trace.request))
        assertEquals("第一段第二段", trace.reply)
        assertTrue("data: " in trace.response && "reasoning_details" in trace.response)
        assertFalse(service.key in trace.request || service.key in trace.response)
        assertTrue(details.getValue("thinkingMs").jsonPrimitive.long >= 0)
        assertTrue(details.getValue("firstTextMs").jsonPrimitive.long <= details.getValue("totalMs").jsonPrimitive.long)
        assertFalse("effort" in details)
        assertFalse("requestEffort" in details)
        assertEquals("reasoning, reasoning_details, reasoning_content", details["fields"]?.jsonPrimitive?.content)
        assertFalse("密文" in details.toString() || "第一步" in details.toString() || service.key in details.toString())
        assertEquals("第一步第二步摘要结束", reply.reasoning()?.text)
        assertEquals("第一段第二段", reply.text)
        state.changeDeveloperMode(false)
        state.current.submit(this, "继续")
        assertNull(state.current.messages.last().extension(DiagnosticsOwner))
        state.changeDeveloperMode(true)
        assertNull(state.current.requestLog()!![state.current.id, reply.id])
        assertFalse("第一步" in calls.last().toString() || "requestModel" in calls.last().toString())
    }

    @Test
    fun reportedEffortIsIndependentOfRequestedEffort() = localServer { service, config ->
        val state = AppState(false)
        state.changeDeveloperMode(true)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service,
            config.copy(thinking = Thinking(manual = listOf(Effort.High), chat = Effort.High)))
        state.current.rename("测试")
        state.current.submit(this, "reported")
        val payload = assertNotNull(state.current.messages.last().extension(DiagnosticsOwner))
        val data = Json.parseToJsonElement(payload).jsonObject
        assertEquals("high", data["requestEffort"]?.jsonPrimitive?.content)
        assertEquals("low", data["effort"]?.jsonPrimitive?.content)
        assertEquals("6", data["reasoningTokens"]?.jsonPrimitive?.content)
        assertEquals("9", data["cached"]?.jsonPrimitive?.content)
        assertEquals("200", data["status"]?.jsonPrimitive?.content)
        assertFalse("thinkingMs" in data)
        assertEquals("stop", data["finish"]?.jsonPrimitive?.content)
    }

    @Test
    fun modelRequestsSeparateRetriesAndShareCachedBodiesWithChat() = localServer { service, config ->
        val cache = createTempDirectory().toFile()
        try {
            val state = AppState(false, requestDirectory = cache)
            state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
            state.listModels(service)
            assertNull(state.requestLog)
            state.changeDeveloperMode(true)
            val log = assertNotNull(state.requestLog)
            state.listModels(service)
            val chat = state.current
            chat.submit(this, "retry")
            while (chat.title != "第一段第二段") delay(10)
            val records = log.records.value
            assertEquals(listOf("会话标题", "聊天 · 重试 1", "聊天", "获取模型"), records.map { it.purpose })
            val (_, success, failed, models) = records
            assertContains(models.trace!!.text(RequestPart.Request)!!, "GET /proxy/v1/models")
            assertContains(models.trace.text(RequestPart.Response)!!, "deepseek-flash")
            assertNotNull(failed.error)
            assertContains(failed.trace!!.overview, "503")
            assertNull(success.error)
            val trace = assertNotNull(success.trace)
            assertEquals("", trace.request)
            assertContains(trace.text(RequestPart.Request)!!, "retry")
            assertContains(trace.text(RequestPart.Response)!!, "第一段")
            assertEquals("第一段第二段", trace.text(RequestPart.Reply))
            assertEquals(trace.directory, log[chat.id, chat.messages.last().id]?.directory)
            assertFalse(cache.walk().filter { it.isFile }.any { service.key in it.readText() })
            chat.submit(this, "partial")
            val partial = log.records.value.first()
            assertNotNull(partial.error)
            assertContains(partial.trace!!.text(RequestPart.Response)!!, "第一段")
            state.changeDeveloperMode(false)
            assertTrue(log.records.value.isEmpty())
            while (cache.exists()) delay(10)
            assertNotNull(chat.lastRequest)
        } finally { cache.deleteRecursively() }
    }

    @Test
    fun failedReplyRetainsRedactedResponseInMemory() = localServer { service, config ->
        val state = AppState(false)
        state.changeDeveloperMode(true)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        val chat = state.current
        chat.submit(this, "auth")
        val trace = assertNotNull(chat.requestLog()!![chat.id, -chat.active.id])
        assertTrue("401" in trace.overview)
        assertTrue("[已隐藏]" in trace.response)
        assertFalse(service.key in trace.response)
    }

    @Test
    fun disabledModelOmitsReasoningParametersOnBothProtocols() = localServer { local, config ->
        val settings = Thinking(manual = listOf(Effort.High), enabled = false)
        for (protocol in ServiceProtocol.chatProtocols) {
            val service = ChatService(local.id, local.name, local.url, local.key, protocol = protocol)
            ChatCompletions.stream(service, config.copy(thinking = settings), listOf(PromptPart("user", "测试")),
                0, {}, {}, Effort.High)
            val body = calls.last()
            assertFalse("reasoning_effort" in body || "reasoning" in body || "thinking" in body)
        }
    }

    @Test
    fun responsesKeepsReasoningSeparateAtExtendedEfforts() = localServer { local, config ->
        val service = ChatService(local.id, local.name, local.url, local.key, protocol = ServiceProtocol.Responses)
        val state = AppState(false)
        state.changeDeveloperMode(true)
        val levels = listOf(Effort.Low, Effort.XHigh, Effort.Max)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service,
            config.copy(thinking = Thinking(manual = levels)))
        state.current.rename("测试")
        for (level in levels) {
            state.setChatEffort(config.id, level)
            state.current.submit(this, "流式摘要")
            val reasoning = calls.last().getValue("reasoning").jsonObject
            assertEquals(level.value, reasoning.getValue("effort").jsonPrimitive.content)
            assertEquals("auto", reasoning.getValue("summary").jsonPrimitive.content)
            assertFalse("模型摘要" in calls.last().toString())
            val message = state.current.messages.last()
            assertEquals("第一段第二段", message.text, state.current.active.error)
            val data = Json.parseToJsonElement(assertNotNull(message.extension(DiagnosticsOwner))).jsonObject
            assertEquals(level.value, data["effort"]?.jsonPrimitive?.content)
            assertEquals("19", data["input"]?.jsonPrimitive?.content)
            val trace = assertNotNull(state.current.requestLog()!![state.current.id, message.id])
            assertEquals(calls.last(), Json.parseToJsonElement(trace.request))
            assertEquals("第一段第二段", trace.reply)
            assertTrue("event: response.reasoning_summary_text.delta" in trace.response)
            assertEquals("模型摘要", message.reasoning()?.text)
            assertFalse(message.interrupted, "effort=$level")
        }
        state.current.submit(this, "尾部摘要")
        assertEquals("补充摘要", state.current.messages.last().reasoning()?.text)
    }

    @Test
    fun importedCardPreviewMatchesRequestAndEditingKeepsSnapshot() = localServer { service, config ->
        val state = sampleState()
        val card = readCharacterCard("""{"spec":"chara_card_v3","data":{
            "name":"灯塔守卫","first_mes":"码头见","alternate_greetings":["钟楼见"],
            "personality":"冷漠","system_prompt":"隐藏指令",
            "character_book":{"entries":[{"keys":["码头"],"content":"渡口在东岸"}]}
        }}""".encodeToByteArray())
        val role = card.role.copy(defaultOpening = 1)
        assertTrue(state.saveCharacter(card.copy(role = role), startChat = true))
        val chat = state.current
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        val input = "我们去码头吧"
        val preview = chat.buildPrompt(input = input)
        chat.submit(this, input)
        val sent = calls.single().getValue("messages").jsonArray.map { it.jsonObject }
        val protocol = assertNotNull(ServiceProtocol.forEndpoint(chat.lastRequest?.scope?.endpoint))
        assertEquals(preview.modelMessages().map { protocol.inputRole(it.role) }, sent.map { it.getValue("role").jsonPrimitive.content })
        assertEquals(preview.modelMessages().map { it.text }, sent.map { it.getValue("content").jsonPrimitive.content })
        assertEquals(listOf("渡口在东岸", "钟楼见", input), preview.drop(1).map { it.text })
        assertContains(preview.first().text, "冷漠")
        assertFalse("隐藏指令" in sent.toString())
        state.editCharacter(role)
        val edit = assertNotNull(state.characterDraft)
        assertTrue(state.saveCharacter(edit.copy(role = role.copy(personality = "热情")), false))
        assertContains(chat.buildPrompt().first().text, "热情")
        val profile = state.library.profiles.getValue("rain")
        assertTrue(state.savePersona(profile.copy(bio = "船长")))
        state.selectPreset(PromptPreset.Light)
        assertContains(chat.buildPrompt().first().text, "船长")
        assertTrue(chat.buildPrompt().none { it.text == "渡口在东岸" })
        chat.selectOpening(0)
        assertEquals("码头见", chat.messages.single().text)
        assertEquals(1, calls.size)
        assertEquals(preview, chat.lastRequest?.parts)
    }

    @Test
    fun bothProtocolsKeepTheTurnBeforeCustomUserAndAssistantPrompts() = localServer { local, config ->
        for (protocol in ServiceProtocol.chatProtocols) {
            val service = ChatService(local.id, local.name, local.url, local.key, protocol = protocol)
            val state = AppState(false)
            state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
            val chat = state.current
            chat.rename("自定义编排")
            val settings = chat.preset.defaults.attach(PromptText("要求", "写一句"), PresetModule.Chat, PromptRole.User)
                .attach(PromptText("示范", "雨停了"), PresetModule.Chat, PromptRole.Assistant)
            state.updatePreset(chat.preset, settings.move(settings.blocks.lastIndex, settings.blocks.lastIndex - 2))
            chat.draft = "到站了吗"
            val preview = chat.preview.parts
            chat.submit(this, chat.draft)
            assertEquals(preview, chat.lastRequest?.parts)
            val body = calls.last()
            val sent = (body["messages"] ?: body.getValue("input")).jsonArray.map { it.jsonObject }
            assertEquals(listOf("user", "user", "assistant"), sent.takeLast(3).map { it.getValue("role").jsonPrimitive.content })
            assertEquals(preview.modelMessages().map { it.text }, sent.map {
                val content = it.getValue("content")
                if (content is JsonArray) content.single().jsonObject.getValue("text").jsonPrimitive.content
                else content.jsonPrimitive.content
            })
        }
    }

    @Test
    fun switchingExperienceRebuildsTheRequestWithoutDebugData() = localServer { service, config ->
        val state = AppState(false)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        val chat = state.current
        chat.rename("片段测试")
        chat.localPrompt = LocalPrompt("剧场", "窗外在下雨", "只输出台词")
        chat.draft = "出发"
        val preview = chat.promptPlan().compose(debug = true)
        assertTrue(calls.isEmpty())
        chat.submit(this, "出发")
        assertEquals(preview.parts, chat.lastRequest?.parts)
        val sent = calls.single().getValue("messages").jsonArray
        assertEquals(preview.parts.map { it.role }, sent.map { it.jsonObject.getValue("role").jsonPrimitive.content })
        assertEquals(preview.parts.modelMessages().map { it.text }, sent.map { it.jsonObject.getValue("content").jsonPrimitive.content })
        assertTrue(sent.all { it.jsonObject.keys == setOf("role", "content") })
        assertFalse("剧场" in sent.toString())
        chat.localPrompt = null
        chat.submit(this, "再见")
        val second = calls.last().getValue("messages").jsonArray
        assertEquals(listOf("<对话历史>", "出发", "第一段第二段", "</对话历史>", "再见"),
            second.takeLast(5).map { it.jsonObject.getValue("content").jsonPrimitive.content })
        assertFalse("窗外在下雨" in second.toString())
        assertFalse("只输出台词" in second.toString())
        assertEquals(2, calls.size)
    }

    @Test
    fun streamRetryAndOverflowPreserveHistory() = localServer { service, config ->
        val list = ChatCompletions.models(service)
        assertEquals(12345, list.first { it.id == "test" }.capacity)
        assertNull(list.first { it.id == "other" }.capacity)
        val state = AppState(false)
        val chat = state.current
        chat.draft = "draft"
        val item = LibraryItem(config.id, Kind.Model, config.modelId)
        state.configureModel(item, service, config)
        assertTrue(calls.isEmpty())
        assertEquals("draft", chat.draft)
        chat.submit(this, "retry")
        assertEquals(2, calls.size)
        assertEquals(calls[0].getValue("messages"), calls[1].getValue("messages"))
        assertEquals(1024, calls[0].getValue("max_completion_tokens").jsonPrimitive.int)
        assertEquals(listOf("retry", "第一段第二段"), chat.messages.map { it.text })
        chat.submit(this, "overflow")
        assertEquals("overflow", chat.draft)
        assertContains(chat.notice.orEmpty(), "超限")
        assertEquals(2, chat.messages.size)
        assertEquals(listOf("system", "system", "user", "assistant", "system", "user"),
            calls.last().getValue("messages").jsonArray.map { it.jsonObject.getValue("role").jsonPrimitive.content })
        val snapshot = chat.lastRequest
        state.configureModel(item, service, config.copy(capacity = 1025))
        chat.submit(this, "too long")
        assertEquals("too long", chat.draft)
        assertSame(snapshot, chat.lastRequest)
        assertEquals(3, calls.size)
        state.configureModel(item, service, config)
        chat.submit(this, "partial")
        assertEquals(4, calls.size)
        assertTrue(chat.messages.last().interrupted)
        assertEquals("第一段", chat.messages.last().text)
        chat.submit(this, "auth")
        assertEquals(5, calls.size)
        assertTrue(chat.active.awaitingFirstChunk)
        assertContains(chat.active.error.orEmpty(), "鉴权")
        assertTrue(auth.all { it == "Bearer fixture-secret" })
        assertFalse("fixture-secret" in chat.lastRequest.toString())
    }

    @Test
    fun stopAndConnectionFailureKeepLastSentSnapshot() = localServer { service, config ->
        val state = AppState(false)
        state.changeDeveloperMode(true)
        val chat = state.current
        val item = LibraryItem(config.id, Kind.Model, config.modelId)
        state.configureModel(item, service, config)
        chat.draft = "cancel"
        chat.send(this)
        while (chat.messages.size < 2) delay(10)
        chat.draft = "下一条"
        chat.stop()
        delay(500)
        val stopped = state.requestLog!!.records.value.first { it.purpose == "聊天" }
        assertEquals("已停止", stopped.error)
        assertContains(stopped.trace!!.response, "第一段")
        assertEquals("第一段", chat.messages.last().text)
        assertFalse(chat.messages.last().interrupted)
        assertEquals("下一条", chat.draft)
        val sent = assertNotNull(chat.lastRequest)
        val closedPort = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        state.configureModel(item, ChatService(service.id, "离线", "http://127.0.0.1:$closedPort/v1", ""), config)
        state.retryCount(0)
        chat.submit(this, "未连接")
        val failed = state.requestLog!!.records.value.first()
        assertNotNull(failed.error)
        assertTrue(failed.trace!!.response.isEmpty())
        assertTrue(chat.active.awaitingFirstChunk)
        assertSame(sent, chat.lastRequest)
        assertEquals(1, calls.size)
    }

    @Test
    fun titleUsesOneSeparateRequestAndFallsBackOnFailure() = localServer { service, config ->
        val state = AppState(false)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        val chat = state.current
        assertEquals(Role.Assistant.title, chat.title)
        chat.submit(this, "第一句话")
        withTimeout(3000) { while (chat.title != "第一段第二段") delay(10) }
        assertEquals("第一句话", chat.lastRequest?.parts?.last()?.text)
        chat.submit(this, "第二句")
        assertEquals(1, titleCalls.size)
        assertEquals(2, calls.size)
        state.start(Role.Assistant)
        state.current.submit(this, "标题失败，使用第一行\n下一段")
        withTimeout(3000) { while (titleCalls.size < 2) delay(10) }
        assertEquals("标题失败，使用第一行", state.current.title)
        assertEquals(2, titleCalls.size)
        state.start(Role.Lan)
        state.current.rename("保留这个名字")
        state.current.submit(this, "收到")
        assertEquals("保留这个名字", state.current.title)
        assertEquals(2, titleCalls.size)
    }

    @Test
    fun liveCompletionRequiresAFinishedReply() = localServer { service, config ->
        val state = AppState(false)
        state.configureModel(LibraryItem(config.id, Kind.Model, config.modelId), service, config)
        val chat = state.current
        chat.rename("回复实况")
        val results = mutableListOf<Pair<Boolean, Int>>()
        state.beginLiveGeneration = { generation ->
            { completed ->
                assertEquals(chat.id, generation.chatId)
                results.add(completed to requireNotNull(generation.characters).invoke())
            }
        }
        chat.submit(this, "收到")
        chat.submit(this, "partial")
        val interrupted = chat.messages.last()
        assertTrue(interrupted.interrupted)
        chat.regenerate(this, interrupted, replace = true)
        withTimeout(5000) { while (chat.busy) delay(10) }
        assertEquals(interrupted, chat.messages.last())
        assertNotNull(chat.notice)
        assertTrue(chat.editMessage(chat.messages[2], "收到"))
        chat.regenerate(this, interrupted, replace = true)
        withTimeout(5000) { while (chat.busy) delay(10) }
        val replacement = chat.messages.last()
        assertFalse(replacement.interrupted)
        assertEquals(interrupted.id, replacement.id)
        assertEquals(interrupted.contentRevision + 1, replacement.contentRevision)
        assertEquals(listOf(true to 6, false to 3, false to 3, true to 6), results)
    }

    @Test
    fun liveReplyTracksOnlyBodyAndStopsTheOriginalChat() = runBlocking {
        val streaming = CompletableDeferred<Unit>()
        var live: LiveGeneration? = null
        val client = object : ChatClient by ChatCompletions {
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                assertEquals(0, live?.characters?.invoke())
                onText("码头见")
                streaming.complete(Unit)
                awaitCancellation()
            }
        }
        val state = AppState(false, client = client)
        state.beginLiveGeneration = { generation ->
            live = generation
            { completed ->
                assertFalse(completed)
                live = null
            }
        }
        val service = ChatService("demo", "本地", "http://localhost", "")
        state.configureModel(LibraryItem("one", Kind.Model, "test"), service,
            ChatModel("one", service.id, "test", 8192, 1024))
        val chat = state.current
        coroutineScope {
            chat.draft = "去哪？"
            chat.send(this)
            withTimeout(5000) { streaming.await() }
            assertEquals(3, live?.characters?.invoke())
            state.start(Role.Nan)
            assertNotSame(chat, state.current)
            assertNotNull(live).stop()
            assertNull(live)
        }
        assertFalse(chat.generating)
        assertEquals("码头见", chat.messages.last().text)
    }

    @Test
    fun manualRenameWinsEvenIfTitleArrivesLater() = runBlocking {
        val titleStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = object : ChatClient by ChatCompletions {
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit,
                effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                onSent()
                if (parts.first().source.isNotEmpty()) onText("我们码头见。")
                else {
                    titleStarted.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    onText("自动标题")
                }
                return null
            }
        }
        val state = AppState(false, client = client)
        var active = 0
        state.beginModelTask = {
            active++
            { active -= 1 }
        }
        val service = ChatService("demo", "本地", "http://localhost", "")
        val model = ChatModel("one", service.id, "test", 8192, 1024)
        state.configureModel(LibraryItem("one", Kind.Model, "test"), service, model)
        coroutineScope {
            state.current.submit(this, "去哪里？")
            titleStarted.await()
            assertTrue(active > 0)
            state.current.rename("手动标题")
            release.complete(Unit)
        }
        assertEquals(0, active)
        assertEquals("手动标题", state.current.title)
        assertEquals("去哪里？", state.current.lastRequest?.parts?.last()?.text)
    }

    @Test
    fun sameModelUnderDifferentServicesSurvivesRestart() = localServer { service, config ->
        val dir = createTempDirectory().toFile()
        val path = dir.resolve("test.db").path
        try {
            val first = LibraryItem(config.id, Kind.Model, config.modelId)
            val second = first.copy(id = "two")
            reopen(path) { state ->
                state.changeDeveloperMode(true)
                state.configureModel(first, service, config)
                state.current.submit(this, "snapshot")
                assertNotNull(state.current.requestLog()!![state.current.id, state.current.messages.last().id])
                assertTrue(state.saveCharacter(CharacterDraft(Role.Nan), true))
                val other = ChatService("other", "另一服务", service.url, "")
                state.configureModel(second, other, config.copy(id = second.id, serviceId = other.id))
                state.retryCount(0)
            }
            assertTrue(service.key in dir.resolve("test.db").readBytes().decodeToString())
            reopen(path) { state ->
                assertEquals(0, state.library.retries)
                assertEquals(second.id, state.library.models[state.current.id])
                assertEquals(first.id, state.library.defaultModel)
                assertFalse(state.library.services.getValue(service.id).needsKey)
                val original = state.chats.single { it.role == Role.Assistant }
                assertTrue(state.loadHistory(original))
                assertEquals("snapshot", original.lastRequest?.parts?.single { it.purpose == PromptPurpose.Turn }?.text)
                val reply = original.messages.last()
                assertNotNull(reply.extension(DiagnosticsOwner))
                assertNull(original.requestLog()!![original.id, reply.id])
                state.current.submit(this, "无密钥的服务")
                original.submit(this, "重启后继续")
                assertEquals(listOf("Bearer ${service.key}", "", "Bearer ${service.key}"), auth.toList())
                val snapshot = assertNotNull(original.lastRequest)
                assertFalse(service.key in snapshot.toString())
                assertTrue(state.delete(first))
                assertEquals(second.id, state.library.models[state.current.id])
                assertNull(state.library.defaultModel)
                assertSame(snapshot, original.lastRequest)
            }
            reopen(path) { state ->
                assertEquals(service.key, state.library.services.getValue(service.id).key)
                assertTrue(state.library.services.getValue("other").key.isEmpty())
                val original = state.chats.single { it.role == Role.Assistant }
                assertTrue(state.loadHistory(original))
                assertEquals("重启后继续", original.lastRequest?.parts?.single { it.purpose == PromptPurpose.Turn }?.text)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
