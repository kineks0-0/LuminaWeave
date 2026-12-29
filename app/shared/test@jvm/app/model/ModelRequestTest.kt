package io.github.kineks0_0.luminaweave.app.model

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.*

class ModelRequestTest {
    @Test
    fun cacheFollowsStartOrderAndDoesNotReviveClosedRequests() = runBlocking {
        val root = createTempDirectory().toFile()
        try {
            val cache = root.resolve("requests")
            val log = RequestLog(cache)
            fun start() = assertNotNull(log.start("聊天", "本地", "test"))
            val text = "x".repeat(1024 * 1024) + "最后一句"
            val bytes = byteArrayOf(1, 2, 3)
            val first = start()
            val pending = start()
            val trace = log.finish(first, RequestTrace("{}", text, text, text), null, 20, listOf(bytes), bytes)
            assertTrue(trace.request.isEmpty() && trace.response.isEmpty() && trace.reply.isEmpty())
            for (part in RequestPart.entries) assertEquals(text, trace.text(part))
            assertContentEquals(bytes, trace.inputs.single().read())
            assertContentEquals(bytes, trace.output?.read())
            repeat(98) { start() }
            assertEquals(first.id, log.records.value.last().id)
            start()
            assertEquals(100, log.records.value.size)
            assertEquals(pending.id, log.records.value.last().id)
            withTimeout(5000) { while (trace.directory!!.exists()) delay(10) }
            assertNull(trace.output?.read())
            assertNull(trace.text(RequestPart.Request))
            log.close()
            log.finish(pending, RequestTrace("{}", "late", "reply"), null, 10)
            assertNull(log.start("迟到的请求", "本地", "test"))
            assertTrue(log.records.value.isEmpty())
            assertFalse(cache.exists())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun startupClearsOnlyTheDebugCacheAndMissingBodiesKeepTheirOverview() = runBlocking {
        val root = createTempDirectory().toFile()
        try {
            val saved = root.resolve("saved.png").apply { writeText("picture") }
            val cache = root.resolve("requests").apply { mkdir() }
            cache.resolve("old").writeText("last run")
            val state = AppState(false, requestDirectory = cache)
            withTimeout(5000) { while (cache.exists()) delay(10) }
            state.changeDeveloperMode(true)
            val log = assertNotNull(state.requestLog)
            val entry = assertNotNull(log.start("输入预测", "本地", "test"))
            log.finish(entry, RequestTrace("{}", "draft", "reply"), null, 100)
            cache.deleteRecursively()
            val trace = assertNotNull(log.records.value.single().trace)
            assertEquals("{}", trace.overview)
            assertNull(trace.text(RequestPart.Response))
            assertEquals("picture", saved.readText())
        } finally { root.deleteRecursively() }
    }
}
