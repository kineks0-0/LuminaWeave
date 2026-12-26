package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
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
        val results = agentReply(service.protocol, request, body).map { AgentResult(it, args) }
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
            """{"choices":[{"finish_reason":"stop","message":{"content":"无需查询"}}]}""").isEmpty())
        assertTrue(agentReply(ServiceProtocol.Responses, request, """{"status":"completed","output":[]}""").isEmpty())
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
