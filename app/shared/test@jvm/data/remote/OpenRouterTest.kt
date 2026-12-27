package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.app.Illustration
import io.github.kineks0_0.luminaweave.app.ModelBatch
import io.github.kineks0_0.luminaweave.app.ModelOptions
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.platform.portraitPng
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class OpenRouterTest {
    private suspend fun catalog(modelsStatus: Int = 200, imagesStatus: Int = 200): List<ListedModel> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val service = ChatService("router", "OpenRouter", "http://127.0.0.1:${server.address.port}/api/v1", "key",
            preset = ServicePreset.OpenRouter)
        server.createContext("/api/v1/") { call ->
            val images = call.requestURI.path.endsWith("/images/models")
            val body = if (images) """{"data":[
                {"id":"both","architecture":{"input_modalities":["text","image"],"output_modalities":["text","image"]},
                 "supported_parameters":{"input_references":{"min":0,"max":1}}}]}"""
            else """{"data":[
                {"id":"both","architecture":{"output_modalities":["text","image"]},"endpoints":["/api/v1/chat/completions"]},
                {"id":"chat:batch","architecture":{"output_modalities":["text"]},"endpoints":["/api/v1/batches"]},
                {"id":"jev","architecture":{"output_modalities":["decisions"]},"endpoints":["/api/v1/decisions"]},
                {"id":"cloudflare/clairic","architecture":{"output_modalities":["decisions"]},"endpoints":["/api/alpha/extractions"]}]}"""
            val bytes = body.encodeToByteArray()
            call.sendResponseHeaders(if (images) imagesStatus else modelsStatus, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            return ChatCompletions.models(service)
        } finally { server.stop(0) }
    }

    @Test fun excludesBatchOnlyChat() = runBlocking {
        assertEquals(listOf("both"), catalog().filter { it.modalities.chat }.map { it.id })
    }

    @Test fun excludesExtractionOnlyDecisions() = runBlocking {
        assertEquals(listOf("jev"), catalog().filter { it.modalities.decisions }.map { it.id })
    }

    @Test fun preservesChatWhenImageDirectoryFails() = runBlocking {
        val models = catalog(imagesStatus = 503)
        assertEquals(listOf("both", "jev"), models.map { it.id })
        assertTrue(models.first().modalities.chat)
        assertFalse(models.first().modalities.supportsImage())
        assertTrue(models.last().modalities.decisions)
    }

    @Test fun imageDirectoryCannotGrantChatAndBothFailuresAreReported() = runBlocking {
        val image = catalog(modelsStatus = 503).single()
        assertTrue(image.modalities.draw && image.modalities.edit && !image.modalities.chat)
        val error = assertFailsWith<ChatFailure> { catalog(401, 503) }
        assertContains(error.hint, "401")
    }

    @Test fun referenceLimitIncludesBaseAndSurvivesRestart() = withDatabase { path ->
        val service = ChatService("router", "OpenRouter", ServicePreset.OpenRouter.baseUrl, "fixture")
        val options = ModelOptions(service.preset, emptyMap(), catalog().associateBy { it.id })
        val batch = ModelBatch(service.id)
        batch.applySelection(listOf("both"), emptySet(), options)
        val model = batch.rows.single().model
        reopen(path) { state ->
            state.configureModel(model.item(""), service, model)
            state.selectImageModel(model.id)
        }
        reopen(path) { state ->
            assertEquals(1, state.library.imageModel?.modalities?.maxReferences)
            val picture = LibraryImage.Bytes(portraitPng(null, "图"))
            val error = assertFailsWith<IllegalStateException> {
                state.imageTasks.submit(Illustration(1, 2, 3, "雪景"), listOf(picture), picture)
            }
            assertContains(error.message.orEmpty(), "最多支持 1 张")
        }
    }

    @Test fun oldDecisionServiceKeepsItsKeyAndAcceptsChat() = withDatabase { path ->
        val preset = ServicePreset.OpenRouter
        reopen(path) { state ->
            state.updateService(ChatService("router", preset.name, preset.baseUrl, "fixture", protocol = ServiceProtocol.Decisions))
        }
        reopen(path) { state ->
            val service = state.library.services.getValue("router")
            assertEquals("fixture", service.key)
            assertEquals(preset, service.preset)
            assertEquals(ServiceProtocol.ChatCompletions, service.protocol)
        }
    }

    @Test fun oneServiceListsAndRoutesAllThreeKinds() = checkRoutes(ServicePreset.OpenRouter.newService().protocol)

    @Test fun responsesOnlyChangesTextRouting() = checkRoutes(ServiceProtocol.Responses)

    private fun checkRoutes(protocol: ServiceProtocol) = runBlocking {
        val preset = ServicePreset.OpenRouter
        assertTrue(preset.newService().needsKey)
        assertEquals(preset, ServicePreset.forUrl("https://openrouter.ai/api/v1"))
        assertNull(ServicePreset.forUrl("https://openrouter.ai.example.org/api/v1"))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val service = ChatService("router", preset.name, "http://127.0.0.1:${server.address.port}/api/v1", "key",
            preset = preset, protocol = protocol)
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val png = portraitPng(null, "示例")
        server.createContext("/api/v1/") { call ->
            val path = call.requestURI.path.removePrefix("/api/v1/")
            val request = call.requestBody.readBytes().decodeToString()
            requests.add(path to request)
            val body = when {
                call.requestHeaders.getFirst("Authorization") != "Bearer key" -> "{}"
                path == "models" && call.requestURI.query == "output_modalities=text,decisions" -> """{"data":[
                    {"id":"chat","architecture":{"output_modalities":["text"]}},
                    {"id":"both","context_length":32000,"architecture":{"output_modalities":["text","image"]}},
                    {"id":"jev","architecture":{"output_modalities":["decisions"]}}]}"""
                path == "images/models" -> """{"data":[
                    {"id":"both","architecture":{"input_modalities":["text","image"],"output_modalities":["image","text"]}},
                    {"id":"art","architecture":{"input_modalities":["text"],"output_modalities":["image"]}},
                    {"id":"edit","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
                     "supported_parameters":{"input_references":{"min":1}}}]}"""
                path == "chat/completions" -> {
                    call.responseHeaders.add("Content-Type", "text/event-stream")
                    """data: {"id":"1","created":1,"model":"chat","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"好"},"finish_reason":"stop"}]}

data: [DONE]

"""
                }
                path == "responses" -> {
                    call.responseHeaders.add("Content-Type", "text/event-stream")
                    """event: response.output_text.delta
data: {"type":"response.output_text.delta","sequence_number":1,"output_index":0,"content_index":0,"item_id":"msg_1","delta":"好"}

event: response.completed
data: {"type":"response.completed","sequence_number":2,"response":{"id":"resp_1","model":"chat","created_at":1,"status":"completed","output":[],"parallel_tool_calls":false,"text":{}}}

"""
                }
                path == "decisions" -> """{"answers":{"show":{"noul":0.8}}}"""
                path == "images/generations" -> """{"data":[{"b64_json":"${Base64.encode(png)}"}]}"""
                else -> "{}"
            }.encodeToByteArray()
            call.sendResponseHeaders(200, body.size.toLong())
            call.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val log = RequestLog()
            val client = OpenAIChatClient(log = { log })
            val models = client.models(service)
            assertEquals(listOf("art", "both", "chat", "edit", "jev"), models.map { it.id })
            val options = ModelOptions(preset, emptyMap(), models.associateBy { it.id })
            val batch = ModelBatch(service.id)
            batch.applySelection(options.available, emptySet(), options)
            val saved = batch.rows.map { it.model }.associateBy { it.modelId }
            assertTrue(saved.values.all { it.serviceId == service.id })
            assertTrue(saved.getValue("chat").modalities.chat)
            val text = StringBuilder()
            client.stream(service, saved.getValue("chat"), listOf(PromptPart("user", "你好")), 0, {}, { text.append(it) })
            assertEquals("好", text.toString())
            assertEquals(protocol.path, requests.last().first)
            val mixed = saved.getValue("both")
            assertEquals(32000, mixed.capacity)
            assertTrue(mixed.modalities.chat && mixed.modalities.edit && mixed.modalities.draw)
            assertTrue(saved.getValue("art").modalities.draw)
            val edit = saved.getValue("edit")
            assertTrue(edit.modalities.edit && !edit.modalities.draw)
            val judge = saved.getValue("jev")
            assertTrue(judge.modalities.decisions && !judge.modalities.chat)
            val task = DecisionTask(buildJsonObject {}, buildJsonObject { put("show", yesNo("显示？")) })
            assertTrue(task.decode(client.decisions(service, judge, task), DecisionMode.decision).yes("show"))
            assertContentEquals(png, ImageApi.generate(ImageEndpoint(service, "art", log, ImageRatio.Widescreen), "雨景", emptyList()))
            assertContains(requests.last().second, "\"aspect_ratio\":\"16:9\"")
            assertContentEquals(png, ImageApi.generate(ImageEndpoint(service, "edit", log, ImageRatio.Vertical), "雪景", listOf(png)))
            val protocols = log.records.value.asReversed().map {
                Json.parseToJsonElement(it.trace!!.overview).jsonObject.getValue("protocol").jsonPrimitive.content
            }
            assertEquals(listOf(protocol.label, "OpenAI Images", protocol.label,
                "Decisions", "OpenAI Images", "OpenAI Images"), protocols)
            val body = Json.parseToJsonElement(requests.last().second).jsonObject
            assertEquals("9:16", body.getValue("aspect_ratio").jsonPrimitive.content)
            assertFalse("size" in body)
            val ref = body.getValue("input_references").jsonArray.single().jsonObject
            assertEquals("image_url", ref.getValue("type").jsonPrimitive.content)
            assertTrue(ref.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content.startsWith("data:image/png;base64,"))
        } finally { server.stop(0) }
    }
}
