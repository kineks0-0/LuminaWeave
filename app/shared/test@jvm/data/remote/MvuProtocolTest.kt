package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class MvuProtocolTest {
    private val patch = """[{"op":"delta","path":"/金币","value":100}]"""
    private val expected = "<UpdateVariable><JSONPatch>$patch</JSONPatch></UpdateVariable>"

    @Test
    fun toolAndStructuredOutputsUseTheConfiguredService() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val tool = JsonPrimitive("""{"delta":${JsonPrimitive(patch)}}""")
        val text = JsonPrimitive("""{"analysis":"","json_patch":$patch}""")
        for (protocol in ServiceProtocol.chatProtocols) {
            server.createContext("/v1/${protocol.path}") { exchange ->
                val body = Json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
                calls.add(exchange.requestHeaders.getFirst("Authorization").orEmpty() to body)
                val response = when {
                    protocol == ServiceProtocol.Responses && "tools" in body ->
                        """{"status":"completed","output":[{"type":"function_call","name":"mvu_VariableUpdate","arguments":$tool}]}"""
                    protocol == ServiceProtocol.Responses ->
                        """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":$text}]}]}"""
                    "tools" in body ->
                        """{"choices":[{"finish_reason":"tool_calls","message":{"content":null,"tool_calls":[{"function":{"name":"mvu_VariableUpdate","arguments":$tool}}]}}]}"""
                    else -> """{"choices":[{"finish_reason":"stop","message":{"content":$text}}]}"""
                }
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.bufferedWriter().use { it.write(response) }
            }
        }
        server.start()
        try {
            val model = ChatModel("local", "test", "parser", 4096, 512)
            val parts = listOf(PromptPart("system", "更新变量"), PromptPart("user", "获得 100 金币"))
            for (protocol in ServiceProtocol.chatProtocols) {
                val responses = protocol == ServiceProtocol.Responses
                val service = ChatService("test", "解析", "http://127.0.0.1:${server.address.port}/v1",
                    "test-key", protocol = protocol)
                for (format in listOf(MvuFormat.Tool, MvuFormat.Json, MvuFormat.V4)) {
                    assertEquals(expected, ChatCompletions.mvu(service, model, parts, format))
                    val (auth, body) = calls.last()
                    assertEquals("Bearer test-key", auth)
                    assertEquals(JsonPrimitive("parser"), body["model"])
                    assertEquals(JsonPrimitive(false), body["stream"])
                    val messages = body.getValue(if (responses) "input" else "messages").jsonArray
                    assertEquals(JsonPrimitive(if (responses) "developer" else "system"), messages.first().jsonObject["role"])
                    if (format == MvuFormat.Tool) {
                        assertEquals(JsonPrimitive("required"), body["tool_choice"])
                        val item = body.getValue("tools").jsonArray.single().jsonObject
                        val function = if (responses) item else item.getValue("function").jsonObject
                        assertEquals(JsonPrimitive("mvu_VariableUpdate"), function["name"])
                        assertContains(function.getValue("parameters").toString(), "delta")
                    } else {
                        val spec = if (responses) body.getValue("text").jsonObject.getValue("format").jsonObject
                            else body.getValue("response_format").jsonObject
                        if (format == MvuFormat.Json) {
                            assertEquals(JsonPrimitive("json_schema"), spec["type"])
                            assertContains(spec.toString(), "json_patch")
                        } else {
                            assertEquals(JsonPrimitive("json_object"), spec["type"])
                            assertContains(messages.last().toString(), "json_patch")
                        }
                    }
                }
            }
            assertEquals(6, calls.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun acceptsEmptyOrLegacyUpdatesAndRejectsOtherToolsAndIncompleteOutput() = runBlocking {
        suspend fun result(delta: String, name: String = "mvu_VariableUpdate", status: String = "completed"): String {
            val args = JsonPrimitive("""{"delta":${JsonPrimitive(delta)}}""")
            val body = """{"status":"$status","output":[{"type":"function_call","name":"$name","arguments":$args}]}"""
            return mvuResult(ServiceProtocol.Responses, MvuFormat.Tool, Json.parseToJsonElement(body).jsonObject)
        }
        assertEquals(expected, result("<UpdateVariable><Json_patch>$patch</Json_patch></UpdateVariable>"))
        assertEquals("<UpdateVariable><JSONPatch>[]</JSONPatch></UpdateVariable>", result("[]"))
        assertEquals("<UpdateVariable>_.add('金币',100);</UpdateVariable>", result("_.add('金币',100);"))
        assertFailsWith<ChatFailure> { result(patch, "other") }
        assertFailsWith<ChatFailure> { result(patch, status = "incomplete") }
        assertEquals(expected, result("<think><JSONPatch>[]</JSONPatch></think><JSONPatch>[{op:'delta',path:'/金币',value:100,}]</JSONPatch>"))
    }
}
