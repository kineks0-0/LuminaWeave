package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.CompressionPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SummaryTaskTest {
    private val service = ChatService("s", "测试", "http://localhost", "")
    // 扣除压缩指令和输出后固定留 130 Token，确保每批只能装下一条长消息。
    private val capacity = countInput("local", CompressionPreset().instructions()).total + 130 + 60
    private val model = ChatModel("m", service.id, "local", capacity, 60)
    private val calls = mutableListOf<List<PromptPart>>()
    private var failAt = 0
    private var answer = "已记下"
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit,
            effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            assertTrue(countInput(model.modelId, parts).total <= model.inputLimit)
            calls.add(parts)
            if (calls.size == failAt) {
                onText("中断的半份摘要")
                throw ChatFailure("测试中断")
            }
            onText(answer)
            return null
        }
    }

    private fun task(vararg body: String, previous: String = "", config: ChatModel = model): SummaryTask {
        val messages = body.mapIndexed { i, text -> ChatMessage(i + 1, i, i % 2 == 0, text) }
        return SummaryTask(SummaryInput(previous, messages), config)
    }

    private fun bodies() = calls.flatMap { call -> call.dropLast(1).filterNot { it.text.startsWith("已有摘要\n") } }
        .map { it.text.substringAfter('\n') }

    @Test
    fun staleOrFutureSnapshotCannotSupplyHistory() {
        val first = ChatMessage(1, 0, true, "原文")
        val parts = listOf(PromptPart("system", "旧设定"), PromptPart("user", "原文", purpose = PromptPurpose.Turn))
        val snapshot = RequestSnapshot(1, 0L, parts)
        assertEquals(parts, snapshot.forCompression(listOf(first), null, 1))
        assertTrue(snapshot.forCompression(listOf(first.copy(text = "已修改")), null, 1).isEmpty())
        assertTrue(snapshot.copy(node = 3).forCompression(listOf(first), null, 1).isEmpty())
    }

    @Test
    fun oversizedSnapshotFallsBackWithoutLosingTheInstructionsOrTheOriginal() = runBlocking {
        val input = task("原文").input.copy(snapshot = listOf(PromptPart("system", "书".repeat(model.inputLimit + 1))),
            instructions = listOf(PromptPart("user", "记下约定")))
        SummaryTask(input, model).run(client, service, 0)
        assertEquals(listOf("用户\n原文", "记下约定"), calls.single().map { it.text })
        assertFailsWith<ChatFailure> { SummaryTask(input.copy(instructions = emptyList()), model).run(client, service, 0) }
        assertEquals(1, calls.size)
    }

    @Test
    fun onlyStandaloneOverflowMaySplitAMessage() = runBlocking {
        val first = "甲".repeat(80)
        val second = "乙".repeat(80)
        task(first, second, "丙").run(client, service, 0)
        assertEquals(2, calls.size)
        assertEquals(listOf(first, second, "丙"), bodies())
        assertEquals("已有摘要\n已记下", calls[1][0].text)
        assertEquals("角色\n$second", calls[1][1].text)
    }

    @Test
    fun oversizedMessageUsesParagraphThenSentenceThenWholeCodePoints() = runBlocking {
        val paragraph = "东岸".repeat(30) + "\r\n"
        val sentence = "航线".repeat(25) + "。"
        val text = paragraph + sentence + "🌿".repeat(200)
        task(text, previous = "已有约定").run(client, service, 0)
        val fragments = bodies()
        assertEquals(paragraph, fragments[0])
        assertEquals(sentence, fragments[1])
        assertTrue(fragments.none { it.isEmpty() || it.last().isHighSurrogate() || it.first().isLowSurrogate() })
        assertEquals(text, fragments.joinToString(""))
    }

    @Test
    fun retryRepeatsOnlyFailedBatchAndDiscardsPartialOutput() = runBlocking {
        val job = task("甲".repeat(90), "乙".repeat(90), "丙".repeat(90))
        failAt = 2
        assertFailsWith<ChatFailure> { job.run(client, service, 0) }
        assertEquals(answer, job.run(client, service, 0))
        assertEquals(4, calls.size)
        assertEquals(calls[1], calls[2])
        assertTrue(calls.flatten().none { "中断" in it.text })
    }

    @Test
    fun recountsEachNewSummaryAndStopsWhenNoContentFits() = runBlocking {
        answer = "摘".repeat(180)
        val job = task("甲".repeat(90), "乙".repeat(90))
        assertFailsWith<ChatFailure> { job.run(client, service, 0) }
        assertEquals(1, calls.size)
        answer = "  "
        assertFailsWith<ChatFailure> { task("消息").run(client, service, 0) }
        assertEquals(2, calls.size)
    }

    @Test
    fun tokenizerAlsoFitsEachFragmentWithoutLosingText() = runBlocking {
        val text = "很长的一句话🌿".repeat(120)
        task(text, config = model.copy(modelId = "gpt-4o")).run(client, service, 0)
        assertTrue(calls.size > 1)
        assertEquals(text, bodies().joinToString(""))
    }
}
