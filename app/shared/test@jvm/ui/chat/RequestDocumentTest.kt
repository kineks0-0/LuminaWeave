package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.domain.llm.RequestPart
import io.github.kineks0_0.luminaweave.ui.chat.components.request.SearchHit
import io.github.kineks0_0.luminaweave.ui.chat.components.request.findHits
import io.github.kineks0_0.luminaweave.ui.chat.components.request.requestDocument
import kotlin.test.*

class RequestDocumentTest {
    @Test fun jsonKeepsMessageOrderAndCopiesTheRecordedPayload() {
        val raw = """  {"model":"test", "messages":[{"role":"system","content":"一\n二"},{"role":"user","content":"[已隐藏]"}]}"""
        val document = requestDocument(raw, RequestPart.Request)
        assertEquals("格式化", document.format)
        assertEquals(listOf("system", "user"), document.lines.mapNotNull { it.summary?.trim()?.substringBefore(" · ") }
            .filter { it == "system" || it == "user" })
        val line = document.lines.single { it.decoded != null }
        assertEquals("一\n二", line.decoded)
        assertFalse(document.lines[line.parent].expanded)
        assertEquals(raw, document.copyText("", true))
        assertEquals(raw, document.copyText("", false))
        assertEquals(""""content": "[已隐藏]"""", document.copyText("已隐藏", true))
    }

    @Test fun streamingKeepsBoundariesErrorsAndAnUnfinishedLastEvent() {
        val raw = "event: response.output_text.delta\r\ndata: {\"delta\":\r\ndata: \"甲\"}\r\n\r\n" +
            """data: {"choices":[{"delta":{"content":""},"finish_reason":"stop"}]}""" +
            "\n\ndata: [DONE]\n\nevent: error\ndata: interrupted\n\ndata: {\"partial\""
        val document = requestDocument(raw, RequestPart.Response)
        assertEquals("按事件", document.format)
        assertEquals(listOf("甲", "stop", "[DONE]", "interrupted", "{\"partial\""),
            document.lines.filter { it.event != null }.map { it.summary })
        assertEquals(raw, document.copyText("", true))
        assertEquals("data: interrupted", document.copyText("interrupted", true))
        assertEquals(1, findHits(document.lines.map { it.text }, "partial").size)
    }

    @Test fun replyAndMalformedPayloadsPreserveWhitespaceAndContext() {
        val text = "  第一行\n\n**原文**  \n"
        val document = requestDocument(text, RequestPart.Reply)
        assertEquals(text, document.lines.joinToString("\n") { it.text })
        assertEquals(text, document.copyText("", false))
        assertNull(requestDocument("{\"error\":", RequestPart.Response).format)
        assertNull(requestDocument(null, RequestPart.Request).raw)
        assertEquals(listOf(SearchHit(0, 0), SearchHit(0, 4), SearchHit(1, 1)),
            findHits(listOf("testTest", "aTEST"), "TEST"))
    }
}
