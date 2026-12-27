package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.domain.character.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.llm.*
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class AgentProtocolTest {
    private val tool = AgentTool("lookup", "查询", Json.parseToJsonElement(
        """{"type":"object","properties":{"query":{"type":"string"}}}""").jsonObject)
    private val args = buildJsonObject { put("query", "老地方") }

    private fun cardLibrary(protocol: ServiceProtocol) = LibraryData().apply {
        services["s"] = ChatService("s", "本地", "http://localhost", "", protocol = protocol)
        configs["m"] = ChatModel("m", "s", "model", 4096, 512)
        models[0] = "m"
    }

    private class CardClient : ChatClient by ChatCompletions {
        val calls = mutableListOf<AgentRequest>()
        var body = ""
        override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): AgentReply {
            calls.add(request)
            return agentReply(service.protocol, request, body)
        }
    }

    @Test fun cardConversationKeepsPlainRepliesAndToolText() = runBlocking {
        val role = CharacterDraft().role
        val question = "你希望她擅长哪种魔法？"
        val change = JsonPrimitive("""{"changes":{"personality":"沉稳"}}""")
        for (protocol in ServiceProtocol.chatProtocols) {
            val library = cardLibrary(protocol)
            val client = CardClient()
            suspend fun CardDialogue.send(text: String, args: JsonPrimitive? = null): CardDialogue {
                client.body = if (protocol == ServiceProtocol.Responses) {
                    val call = if (args == null) "" else """,{"type":"function_call","call_id":"c","name":"suggest_card","arguments":$args}"""
                    """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"$text"}]}$call]}}"""
                } else {
                    val call = if (args == null) "" else ""","tool_calls":[{"id":"c","function":{"name":"suggest_card","arguments":$args}}]"""
                    """data: {"choices":[{"delta":{"content":"$text"$call},"finish_reason":"stop"}]}"""
                }
                return ask(client, library, role, false, "继续")
            }
            val first = CardDialogue().send(question)
            assertEquals(question, first.turns.single().reply)
            assertTrue(first.changes.isEmpty())
            val next = first.send("她遇事冷静。", change)
            assertEquals("她遇事冷静。", next.turns.last().reply)
            assertEquals(mapOf(CardField.Personality to "沉稳"), next.changes)
            assertContains(client.calls.last().context.toString(), question)
            val followUp = JsonPrimitive("""{"question":"她来自哪里？"}""")
            val mixed = next.send("还差一个信息。", followUp)
            assertEquals("还差一个信息。\n她来自哪里？", mixed.turns.last().reply)
            assertEquals(next.changes, mixed.changes)
            val repeated = mixed.send("她来自哪里？", followUp)
            assertEquals("她来自哪里？", repeated.turns.last().reply)
            val history = client.calls.last().context.getValue("对话").jsonArray
            assertEquals(mixed.turns.last().reply, history.last().jsonObject.getValue("助手").jsonPrimitive.content)
            assertEquals(listOf(true, true, true, true), client.calls.map { it.native })
        }
    }

    @Test fun cardTextOnlyRecognizesWholeInstructions() = runBlocking {
        val library = cardLibrary(ServiceProtocol.ChatCompletions)
        val service = library.services.getValue("s")
        val client = CardClient()
        val role = CharacterDraft().role
        suspend fun CardDialogue.send(reply: String): CardDialogue {
            client.body = """{"choices":[{"finish_reason":"stop","message":{"content":${JsonPrimitive(reply)}}}]}"""
            client.calls.clear()
            return ask(client, library, role, false, "继续")
        }
        val question = CardDialogue().send("""{"question":"她的名字是？"}""")
        assertEquals("她的名字是？", question.turns.single().reply)
        assertTrue(client.calls.single().native)
        val json = """{"changes":{"name":"小雪"}}"""
        val proposed = question.send("```json\n$json\n```")
        assertEquals(mapOf(CardField.Name to "小雪"), proposed.changes)
        assertTrue(client.calls.single().native)
        val info = """{"职业":"医生","年龄":25}"""
        assertEquals(info, proposed.send(info).turns.last().reply)
        assertTrue(client.calls.single().native)
        service.jsonOnlyModels.add("model")
        for (reply in listOf("我已经改好了", "举例：$json", "$json 只是示例", "```json\n$json\n```\n这是一个例子",
            info, "```json\n$info\n```")) {
            val discussion = proposed.send(reply)
            assertEquals(reply, discussion.turns.last().reply)
            assertEquals(proposed.changes, discussion.changes)
            assertFalse(client.calls.single().native)
        }
        assertEquals(proposed.changes, question.send(json).changes)
        assertFalse(client.calls.single().native)
    }

    @Test fun brokenCardTextRetriesWithoutChangingModelCapabilities() = runBlocking {
        val library = cardLibrary(ServiceProtocol.ChatCompletions)
        val service = library.services.getValue("s")
        val client = CardClient()
        for (native in listOf(true, false)) {
            if (!native) service.jsonOnlyModels.add("model")
            for (text in listOf("""{"changes":{"name":"小雪""", "```json\n{\"question\":\n```", """{"name":"小雪"}""",
                "```json\n```")) {
                client.calls.clear()
                client.body = """{"choices":[{"finish_reason":"stop","message":{"content":${JsonPrimitive(text)}}}]}"""
                assertFailsWith<ChatFailure> { CardDialogue().ask(client, library, CharacterDraft().role, false, "继续") }
                assertEquals(listOf(native, false), client.calls.map { it.native })
                assertEquals(native, service.jsonOnlyModels.isEmpty())
            }
        }
    }

    @Test fun onlyCompletedInvalidCardRepliesRetry() = runBlocking {
        for (protocol in ServiceProtocol.chatProtocols) {
            val library = cardLibrary(protocol)
            val client = CardClient()
            val calls = client.calls
            suspend fun check(reply: String, retry: Boolean) {
                calls.clear()
                client.body = reply
                assertFailsWith<ChatFailure> {
                    CardDialogue().ask(client, library, CharacterDraft().role, false, "写一张卡")
                }
                assertEquals(if (retry) listOf(true, false) else listOf(true), calls.map { it.native }, reply)
                assertEquals(calls.first().context, calls.last().context)
            }
            if (protocol == ServiceProtocol.Responses) {
                check("""{"status":"completed","output":[]}""", true)
                check("""{"status":"completed","output":[{"type":"function_call","call_id":"c","name":"suggest_card","arguments":"{"}]}""", true)
                check("""{"status":"completed","output":[{"type":"message","content":[{"type":"refusal"}]}]}""", false)
                check("""{"status":"incomplete","output":[]}""", false)
            } else {
                check("""{"choices":[{"finish_reason":"stop","message":{"content":" "}}]}""", true)
                check("""{"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[{"id":"c","function":{"name":"suggest_card","arguments":"["}}]}}]}""", true)
                check("""{"choices":[{"finish_reason":"stop","message":{"refusal":"无法回答"}}]}""", false)
                check("""{"choices":[{"finish_reason":"length","message":{"content":"..."}}]}""", false)
                check("""{"choices":[{"finish_reason":"tool_calls","message":{"content":"我来整理。"}}]}""", true)
                check("""{"choices":[{"finish_reason":"stop","message":{"content":"我来整理。","tool_calls":{}}}]}""", true)
                val malformed = """data: {"choices":[{"delta":{"tool_calls":[null]}}]}""" + "\n\n"
                check(malformed, false)
                check(malformed + """data: {"choices":[{"delta":{},"finish_reason":"length"}]}""", false)
                check(malformed + """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""", true)
            }
            check("""data: {"error":{"message":"服务错误"}}""", false)
            assertTrue(library.services.getValue("s").jsonOnlyModels.isEmpty())
        }
    }

    @Test fun missingNativeCardCallRecoversWithOneJsonRequest() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val modes = CopyOnWriteArrayList<Boolean>()
        server.createContext("/v1/chat/completions") { exchange ->
            val native = "tools" in Json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
            modes.add(native)
            val content = JsonPrimitive("""{"changes":{"personality":"沉稳"}}""")
            val reply = if (native) """data: {"choices":[{"delta":{"content":"我来整理。"},"finish_reason":"tool_calls"}]}"""
                else """{"choices":[{"message":{"content":$content},"finish_reason":"stop"}]}"""
            exchange.responseHeaders.add("Content-Type", if (native) "text/event-stream" else "application/json")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter().use { it.write(reply + "\n\n") }
        }
        server.start()
        try {
            val library = cardLibrary(ServiceProtocol.ChatCompletions)
            val service = ChatService("s", "本地", "http://127.0.0.1:${server.address.port}/v1", "")
            library.services["s"] = service
            val next = CardDialogue().ask(ChatCompletions, library, CharacterDraft().role, false, "性格沉稳")
            assertEquals(listOf(true, false), modes.toList())
            assertTrue(service.jsonOnlyModels.isEmpty())
            assertEquals(mapOf(CardField.Personality to "沉稳"), next.changes)
            assertEquals("性格沉稳", next.turns.single().user)
        } finally { server.stop(0) }
    }

    @Test fun nativeReviewAndExplicitFallback() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val calls = CopyOnWriteArrayList<JsonObject>()
        val encoded = JsonPrimitive(args.toString())
        for (protocol in ServiceProtocol.chatProtocols) {
            server.createContext("/v1/${protocol.path}") { exchange ->
                val body = Json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
                calls.add(body)
                val native = "tools" in body
                val responses = protocol == ServiceProtocol.Responses
                val model = body.getValue("model").jsonPrimitive.content
                val reject = native && model in listOf("legacy", "bad")
                val answer = when {
                    model == "bad" -> """{"error":{"message":"invalid arguments"}}"""
                    reject -> """{"error":{"message":"Model does not support tools"}}"""
                    !native && responses ->
                        """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":$encoded}]}]}"""
                    !native -> """{"choices":[{"finish_reason":"stop","message":{"content":$encoded}}]}"""
                    responses -> """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","call_id":"c1","name":"lookup","arguments":$encoded}]}}"""
                    else -> """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"lookup","arguments":"{\"query\":"}}]}}]}

data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"老地方\"}"}}]},"finish_reason":"tool_calls"}]}"""
                }
                exchange.responseHeaders.add("Content-Type", if (!reject && native) "text/event-stream" else "application/json")
                exchange.sendResponseHeaders(if (reject) 400 else 200, 0)
                exchange.responseBody.bufferedWriter().use { it.write(answer + "\n\n") }
            }
        }
        server.start()
        try {
            for (protocol in ServiceProtocol.chatProtocols) {
                val service = ChatService("s", "本地", "http://127.0.0.1:${server.address.port}/v1", "", protocol = protocol)
                var executions = 0
                suspend fun query(model: String, previous: List<AgentResult> = emptyList()) =
                    ChatCompletions.runAgent(service, ChatModel("m", "s", model, 4096, 512), tool, JsonObject(emptyMap()), { previous }) {
                        assertEquals(args, it)
                        executions++
                        buildJsonObject { put("地点", "码头") }
                    }
                calls.clear()
                query("native", query("native"))
                assertContains(calls.last().toString(), "c1")
                assertContains(calls.last().toString(), "码头")
                query("legacy", query("legacy"))
                query("legacy")
                assertFailsWith<ChatFailure> { query("bad") }
                assertEquals(listOf(true, true, true, false, false, false, true), calls.map { "tools" in it })
                assertEquals(5, executions)
            }
        } finally { server.stop(0) }
    }

    @Test fun responsesReviewReplaysItemsOnceBeforeBothOutputs() {
        val service = ChatService("s", "本地", "http://localhost", "", protocol = ServiceProtocol.Responses)
        val request = AgentRequest(tool, args)
        val body = """{"status":"completed","output":[
            {"type":"reasoning","id":"rs1","encrypted_content":"opaque","summary":[]},
            {"type":"function_call","id":"fc1","call_id":"c1","name":"lookup","arguments":"{}"},
            {"type":"reasoning","id":"rs2","summary":[]},
            {"type":"function_call","id":"fc2","call_id":"c2","name":"lookup","arguments":"{}"}
        ]}"""
        val results = agentReply(service.protocol, request, body).calls.map { AgentResult(it, args) }
        val review = request.copy(previous = results)
        val model = ChatModel("m", "s", "model", 4096, 512)
        val input = agentRequest(service, model, review).getValue("input").jsonArray
        assertEquals(Json.parseToJsonElement(body).jsonObject["output"], JsonArray(input.subList(2, 6)))
        assertEquals(listOf("c1", "c2"), input.drop(6).dropLast(1).map { it.jsonObject.getValue("call_id").jsonPrimitive.content })
        assertFalse("opaque" in agentRequest(service, model, review.copy(native = false)).toString())
    }

    @Test fun noToolAndInvalidRequestAreNotUnsupported() {
        val request = AgentRequest(tool, args)
        assertTrue(agentReply(ServiceProtocol.ChatCompletions, request,
            """{"choices":[{"finish_reason":"stop","message":{"content":"无需查询"}}]}""").calls.isEmpty())
        assertTrue(agentReply(ServiceProtocol.Responses, request, """{"status":"completed","output":[]}""").calls.isEmpty())
        assertFalse(toolsUnsupported(400, "unsupported field in tools[0].function.parameters"))
        assertFalse(toolsUnsupported(400, """{"error":{"code":"invalid_request_error","message":"Unsupported parameter 'strict' in tools"}}"""))
        assertFalse(toolsUnsupported(400, "Unknown parameter 'temperature' when using tools"))
        assertFalse(toolsUnsupported(400, "Unsupported tools schema"))
        assertTrue(toolsUnsupported(400, "Unsupported parameter: 'tools'"))
        assertTrue(toolsUnsupported(404, "No endpoints found that support tool use."))
        assertTrue(toolsUnsupported(400, "该模型不支持工具调用"))
        assertTrue(toolsUnsupported(422, """{"error":{"param":"tools","message":"not supported"}}"""))
        for (code in listOf(401, 403, 429, 500)) assertFalse(toolsUnsupported(code, "unsupported tools"))
        assertFalse(toolsUnsupported(400, """{"error":{"param":"tools[0].function.parameters","message":"unsupported tools schema"}}"""))
    }
}
