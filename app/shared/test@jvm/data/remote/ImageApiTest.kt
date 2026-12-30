package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.app.ModelOptions
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.domain.llm.ListedModel
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.serviceUrl
import io.github.kineks0_0.luminaweave.platform.cropAvatar
import io.github.kineks0_0.luminaweave.platform.portraitPng
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.io.encoding.Base64
import kotlin.test.*

class ImageApiTest {
    @Test
    fun fixedSizesAreLearnedPerModelAndOperationAndCroppedToTheRequestedRatio() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val calls = CopyOnWriteArrayList<String>()
        val sizes = "auto, 256x256, 512x512, 1024x1024, 1536x1024, 1024x1536, 1792x1024, 1024x1792"
        server.createContext("/") { request ->
            val body = request.requestBody.readBytes().decodeToString()
            val size = Regex("""\d+x\d+""").find(body)!!.value
            calls.add(size)
            val accepted = size in sizes.split(", ") || "custom" in body
            val response = if (accepted) {
                val (w, h) = size.split('x').map(String::toInt)
                val png = ByteArrayOutputStream().apply {
                    ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", this)
                }
                """{"data":[{"b64_json":"${Base64.encode(png.toByteArray())}"}]}"""
            } else """{"error":{"message":"size must be one of $sizes"}}"""
            request.sendResponseHeaders(if (accepted) 200 else 400, 0)
            request.responseBody.use { it.write(response.encodeToByteArray()) }
        }
        server.start()
        try {
            val service = ChatService("test", "test", "http://127.0.0.1:${server.address.port}/v1", "")
            suspend fun draw(ratio: ImageRatio, model: String = "fixed", refs: List<ByteArray> = emptyList()) {
                val bytes = ImageApi.generate(ImageEndpoint(service, model, ratio = ratio), "灯塔", refs)
                val image = ImageIO.read(bytes.inputStream())
                assertEquals(image.width * ratio.height, image.height * ratio.width)
                if (ratio == ImageRatio.Widescreen && model == "fixed") {
                    assertEquals(1792, image.width)
                    assertEquals(1008, image.height)
                }
            }
            draw(ImageRatio.Widescreen)
            draw(ImageRatio.Vertical)
            draw(ImageRatio.Wide)
            draw(ImageRatio.Tall)
            assertEquals(listOf("1536x864", "1792x1024", "1024x1792", "1536x1024", "1024x1536"), calls.toList())
            calls.clear()
            draw(ImageRatio.Widescreen, model = "custom")
            draw(ImageRatio.Widescreen, refs = listOf(portraitPng(null, "雨")))
            assertEquals(listOf("1536x864", "1536x864", "1792x1024"), calls.toList())
            calls.clear()
            val ou = ChatService("ou", "OpenUncensored", service.url, "key", preset = ServicePreset.OpenUncensored)
            ImageApi.generate(ImageEndpoint(ou, "draw", ratio = ImageRatio.Widescreen), "灯塔", emptyList())
            ImageApi.generate(ImageEndpoint(ou, "edit", ratio = ImageRatio.Tall), "雨景", listOf(portraitPng(null, "雨")))
            assertEquals(listOf("1792x1024", "1024x1536"), calls.toList())
        } finally { server.stop(0) }
    }

    @Test
    fun imageModelDiscoveryUsesOperationsAndFallsBackOnlyForMissingRoutes() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val calls = CopyOnWriteArrayList<String>()
        server.createContext("/") { request ->
            val path = request.requestURI.path
            calls.add(path)
            val dedicated = path.endsWith("/images/models")
            val status = if (dedicated) path.split('/')[1].toInt() else 200
            val body = when {
                status != 200 -> """{"error":"unavailable"}"""
                dedicated -> """{"data":[{"id":"draw","operations":["generate"]},{"id":"edit","operations":["edit"]},
                    {"id":"both","operations":["generate","edit"]},{"id":"other"}]}"""
                else -> """{"data":[{"id":"chat"},{"id":"vision","input_modalities":["text","image"]},
                    {"id":"paint","output_modalities":["image"]},{"id":"known"}]}"""
            }
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(status, 0)
            request.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            suspend fun options(status: Int): ModelOptions {
                calls.clear()
                val service = ChatService("art", "Images", "http://127.0.0.1:${server.address.port}/$status/v1/images/",
                    "key", protocol = ServiceProtocol.Images)
                val listed = ChatCompletions.models(service).associateBy { it.id }
                val catalog = mapOf("known" to ListedModel("known", output = setOf(Modality.Image)))
                return ModelOptions(null, catalog, listed, imagesOnly = true)
            }
            val images = options(200)
            assertEquals(listOf("/200/v1/images/models"), calls.toList())
            assertEquals(listOf("both", "draw", "edit", "other"), images.available)
            assertTrue(images.details("draw").modalities.run { draw && !edit })
            assertTrue(images.details("edit").modalities.run { !draw && edit })
            assertTrue(images.details("both").modalities.run { draw && edit })
            for (status in listOf(404, 405)) {
                assertEquals(listOf("known", "paint"), options(status).available)
                assertEquals(listOf("/$status/v1/images/models", "/$status/v1/models"), calls.toList())
            }
            for (status in listOf(401, 403, 429, 500)) {
                assertFailsWith<ChatFailure> { options(status) }
                assertEquals(listOf("/$status/v1/images/models"), calls.toList())
            }
        } finally { server.stop(0) }
    }

    @Test
    fun openUncensoredListsChatAndImagesOnOneConnection() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val preset = ServicePreset.OpenUncensored
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { request ->
            val path = request.requestURI.path
            val images = path.endsWith("/images/models")
            val body = if (images) """{"data":[{"id":"draw","operations":["generate"]},
                {"id":"edit","operations":["edit"],"max_input_images":3}]}"""
            else """{"data":[{"id":"vision","input_modalities":["text","image"],"context_length":64000},
                {"id":"offline","available":false}]}"""
            val status = when {
                request.requestHeaders.getFirst("Authorization") != "Bearer key" -> 401
                path == "/partial/images/models" || path == "/only-images/models" -> 503
                else -> 200
            }
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(status, 0)
            request.responseBody.use { it.write(body.encodeToByteArray()) }
        }
        server.start()
        try {
            suspend fun models(path: String, protocol: ServiceProtocol = ServiceProtocol.ChatCompletions) =
                ChatCompletions.models(ChatService("ou", preset.name, "$base/$path", "key", preset = preset, protocol = protocol))
                    .associateBy { it.id }
            val options = ModelOptions(preset, emptyMap(), models("v1"))
            assertEquals(listOf("draw", "edit", "vision"), options.available.toList())
            assertTrue(options.details("vision").modalities.run { chat && Modality.Image in input && !supportsImage() })
            assertEquals(64000, options.details("vision").capacity)
            assertTrue(options.details("draw").modalities.run { draw && !edit && !chat })
            assertTrue(options.details("edit").modalities.run { !draw && edit && maxReferences == 3 })
            assertEquals(setOf("vision"), models("partial").keys)
            assertEquals(setOf("draw", "edit"), models("only-images", ServiceProtocol.Responses).keys)
            val images = ModelOptions(preset, emptyMap(), models("v1", ServiceProtocol.Images), imagesOnly = true)
            assertEquals(3, images.details("edit").modalities.maxReferences)
        } finally { server.stop(0) }
    }

    @Test
    fun imageServiceNormalizesTheEndpointOnce() {
        val base = "https://proxy.example.org/prefix/v1"
        for (suffix in listOf("", "/", "/images", "/images/", "/images/models", "/images/generations", "/images/edits/")) {
            assertEquals(base, serviceUrl(base + suffix))
            val service = ChatService("i", "Images", base + suffix, "", protocol = ServiceProtocol.Images)
            assertEquals("$base/images", service.endpoint)
        }
        assertEquals("https://api.openai.com/v1/images", ChatService.openAIImages().endpoint)
        assertEquals("https://images/v1", serviceUrl("https://images"))
    }

    @Test
    fun generationEditsAndDownloadUseTheCorrectBodiesAndCredentials() = runBlocking {
        val image = portraitPng(null, "雨")
        val card = CharacterExport(Role("port", "港城")).png()
        val calls = CopyOnWriteArrayList<Triple<String, String?, String>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        val log = RequestLog()
        val endpoint = ImageEndpoint(ChatService("local", "local", "$base/v1", "secret"), "art-model", log)
        server.createContext("/") { request ->
            val path = request.requestURI.path
            val body = request.requestBody.readBytes().decodeToString()
            calls.add(Triple(path, request.requestHeaders.getFirst("Authorization"), body))
            val bytes = if ("reject" in body) """{"error":{"message":"Prompt too long"}}""".encodeToByteArray()
            else if ("broken" in body) """{"data":[{"b64_json":"!!!"}]}""".encodeToByteArray()
            else if ("proxy" in body) """{"error":{"message":"bad key secret"}}""".encodeToByteArray()
            else if ("invalid" in body) """{"data":[{"b64_json":"YWJj"}]}""".encodeToByteArray()
            else when (path) {
                "/image" -> image
                "/v1/images/edits" -> """{"data":[{"url":"$base/image"}]}""".encodeToByteArray()
                else -> """{"data":[{"b64_json":"${Base64.encode(image)}"}]}""".encodeToByteArray()
            }
            request.sendResponseHeaders(if ("reject" in body) 400 else 200, bytes.size.toLong())
            request.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            assertContentEquals(image, ImageApi.generate(endpoint, "雨景", emptyList()))
            assertContentEquals(image, ImageApi.generate(endpoint, "改图", listOf(card)))
            assertContentEquals(image, ImageApi.generate(endpoint, "双图", listOf(card, image)))
            val (edit, _, generated) = log.records.value
            val trace = assertNotNull(edit.trace)
            assertContains(trace.request, "双图")
            assertFalse(base in trace.response)
            assertEquals(2, trace.inputs.size)
            assertContentEquals(portraitPng(card, ""), trace.inputs[0].read())
            assertContentEquals(portraitPng(image, ""), trace.inputs[1].read())
            assertContentEquals(image, trace.output?.read())
            assertFalse(Base64.encode(image) in generated.trace!!.response)
            assertContentEquals(image, generated.trace.output?.read())
            assertEquals("/v1/images/generations", calls[0].first)
            assertEquals("Bearer secret", calls[0].second)
            assertContains(calls[0].third, "art-model")
            assertFalse("\"size\"" in calls[0].third)
            assertEquals("/v1/images/edits", calls[1].first)
            assertContains(calls[1].third, "image0.png")
            assertFalse(calls[1].third.contains("tEXtchara"))
            assertNull(calls[2].second)
            assertContains(calls[3].third, "image1.png")
            assertContains(calls[3].third, "image[]")
            val failure = assertFailsWith<ImageFailure> { ImageApi.generate(endpoint, "reject", emptyList()) }
            assertEquals("生图请求失败（HTTP 400）\nPrompt too long", failure.message)
            assertFailsWith<IllegalStateException> { ImageApi.generate(endpoint, "invalid", emptyList()) }
            val dedicated = ImageEndpoint(ChatService("art", "Images", "$base/v1/images/", "images-key",
                protocol = ServiceProtocol.Images), "model", ratio = ImageRatio.Portrait)
            assertContentEquals(image, ImageApi.generate(dedicated, "雪景", emptyList()))
            assertContentEquals(image, ImageApi.generate(dedicated, "下雪", listOf(card)))
            assertEquals(listOf("/v1/images/generations", "/v1/images/edits", "/image"), calls.drop(7).map { it.first })
            assertEquals("Bearer images-key", calls[7].second)
            assertContains(calls[7].third, "\"size\":\"1024x1536\"")
            assertContains(calls[8].third, "name=\"size\"")
            assertContains(calls[8].third, "1024x1536")
            assertNull(calls.last().second)
            assertTrue(cropAvatar(image, .5f).isNotEmpty())
            val broken = assertFailsWith<ImageFailure> { ImageApi.generate(endpoint, "broken", emptyList()) }
            assertEquals("解码 Base64 图片失败（HTTP 200）", broken.summary)
            val proxy = assertFailsWith<ImageFailure> { ImageApi.generate(endpoint, "proxy", emptyList()) }
            assertEquals("读取生图响应失败（HTTP 200）\nbad key [已隐藏]", proxy.message)
            val failed = log.records.value.first()
            assertEquals(proxy.summary, failed.error)
            assertContains(failed.trace!!.response, "bad key [已隐藏]")
            Unit
        } finally { server.stop(0) }
    }
}
