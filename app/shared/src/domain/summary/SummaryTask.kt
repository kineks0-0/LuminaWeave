package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.ReplyEnvelope
import kotlinx.serialization.json.JsonObject
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import io.github.kineks0_0.luminaweave.domain.llm.forTask
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.CompressionPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SummaryInput(
    val previous: String,
    val messages: List<ChatMessage>,
    val instructions: List<PromptPart> = CompressionPreset().instructions(),
    val snapshot: List<PromptPart> = emptyList(),
    val extract: Boolean = false,
    val reference: String = "",
    val earlier: List<PromptPart> = emptyList()
)

/** 截取主请求，保留原有顺序。保留区触发的世界书可能位于首条历史消息之前。 */
internal fun RequestSnapshot.forCompression(
    path: List<ChatMessage>, base: MemorySummary?, covered: Int,
    render: (Int) -> String = { path[it].text }, coveredParts: () -> List<PromptPart> = { emptyList() }
): List<PromptPart> {
    val parts = parts.filterNot { it.purpose == PromptPurpose.Recall || it.purpose == PromptPurpose.Format }
    val turn = path.indexOfFirst { it.id == node }
    var index = base?.covered ?: 0
    if (turn < index || (base != null && base.part !in parts)) return emptyList()
    if (base == null && parts.any { it.purpose == PromptPurpose.Summary }) return emptyList()
    if ((index until maxOf(turn + 1, covered)).any { path[it].hiddenFromPrompt }) return emptyList()
    // 本轮输入可以排在历史之前。按用途核对原文，截取时排除保留区内的本轮输入。
    val current = parts.singleOrNull { it.purpose == PromptPurpose.Turn } ?: return emptyList()
    if (current.text != render(turn) || !path[turn].fromUser) return emptyList()
    var end = parts.size
    for ((position, part) in parts.withIndex()) {
        if (part === current && index == turn && covered == turn) end = position
        if (part.purpose != PromptPurpose.History) continue
        if (index >= turn) return emptyList()
        val message = path[index]
        if (render(index) != part.text || message.fromUser != (part.role == "user")) return emptyList()
        if (index == covered) end = position
        index++
    }
    if (index != turn) return emptyList()
    if (covered <= turn) {
        // 仅从快照中剔除覆盖区无法命中的条目，不把重新扫描到的其他条目加入快照。
        val inScope by lazy { coveredParts().toSet() }
        return parts.take(end).filterNot { it === current || (it.purpose == PromptPurpose.WorldBook && it !in inScope) }
    }
    return parts + (turn + 1 until covered).mapNotNull {
        val text = render(it).takeIf(String::isNotBlank) ?: return@mapNotNull null
        PromptPart(if (path[it].fromUser) "user" else "assistant", text, purpose = PromptPurpose.History)
    }
}

/** 未复用快照时，以待整理的资料提交原文，发言人写在正文首行。 */
internal fun ChatMessage.asCompressionPart(body: String = text): PromptPart {
    val speaker = if (fromUser) "用户" else "角色"
    return PromptPart("user", "$speaker\n$body")
}

/** 只在整批成功后推进进度。临时摘要随任务保存在内存中，不写入聊天或主请求快照。 */
internal class SummaryTask(val input: SummaryInput, val model: ChatModel) {
    private var progress = Cursor(0, 0)
    private var summary = input.previous
    val extracted = mutableListOf<Pair<IntRange, Map<String, JsonObject>>>()
    var usedSnapshot = false
        private set
    var usedReference = false
        private set

    private data class Cursor(val message: Int, val offset: Int)
    private data class Batch(val parts: List<PromptPart>, val next: Cursor)

    // 用户主动改用聊天模型时，沿用成功批次的摘要，剩余原文按新预算重新分批。
    fun continueWith(config: ChatModel, next: SummaryInput) = SummaryTask(next, config).also {
        it.extracted.addAll(extracted)
        it.usedReference = usedReference
        it.usedSnapshot = usedSnapshot
        it.progress = progress
        it.summary = summary
    }

    suspend fun run(client: ChatClient, service: ChatService, retries: Int): String {
        while (progress.message < input.messages.size) {
            val batch = withContext(Dispatchers.Default) { nextBatch() }
            val output = StringBuilder()
            val decoder = if (input.extract) ReplyEnvelope { output.append(it) } else null
            client.forTask("记忆压缩").stream(service, model, batch.parts, retries, onSent = {}, onText = {
                if (decoder != null) decoder.append(it) else output.append(it)
            }, effort = model.thinking.compressionEffort)
            val blocks = decoder?.finish().orEmpty()
            if (output.isBlank()) throw ChatFailure("记忆压缩模型未返回正文")
            if (blocks.isNotEmpty()) {
                val end = batch.next.message + if (batch.next.offset > 0) 1 else 0
                extracted.add((progress.message until end) to blocks)
            }
            summary = output.toString().trim()
            progress = batch.next
        }
        return summary
    }

    // 先确定这一批能容纳的新原文，参考内容只用剩余空间。
    private fun batch(parts: List<PromptPart>, next: Cursor): Batch {
        if (input.reference.isEmpty() || progress != Cursor(0, 0)) return Batch(parts, next)
        val index = parts.size - input.instructions.size
        val request = parts.toMutableList()
        request.add(index, PromptPart("user", input.reference, "相邻原文"))
        if (countInput(model, request).total > model.inputLimit) return Batch(parts, next)
        usedReference = true
        return Batch(request, next)
    }

    private fun nextBatch(): Batch {
        if (input.instructions.isEmpty()) throw ChatFailure("请在压缩记忆预设中启用至少一条提示词")
        if (progress.message == 0 && progress.offset == 0 && input.snapshot.isNotEmpty()) {
            val request = input.snapshot + input.instructions
            if (countInput(model, request).total <= model.inputLimit) {
                usedSnapshot = true
                return batch(request, Cursor(input.messages.size, 0))
            }
        }
        // 快照不可用或整轮放不下时，只按基础摘要和待压缩原文分批。
        val parts = mutableListOf<PromptPart>()
        if (progress == Cursor(0, 0)) parts.addAll(input.earlier)
        if (summary.isNotEmpty()) parts.add(PromptPart("user", "已有摘要\n$summary"))
        var space = model.inputLimit - countInput(model, parts + input.instructions).total
        val envelope = countInput(model, emptyList()).total
        fun cost(part: PromptPart) = countInput(model, listOf(part)).total - envelope

        var cursor = progress
        while (cursor.message < input.messages.size) {
            val message = input.messages[cursor.message]
            val text = message.text.drop(cursor.offset)
            val whole = message.asCompressionPart(text)
            val size = cost(whole)
            if (size > space) {
                // 本批还有其他消息时先结批，下一批用最新摘要重新计算整条消息是否放得下。
                if (cursor != progress) break
                val end = splitPoint(text) { cost(message.asCompressionPart(it)) <= space }
                parts.add(message.asCompressionPart(text.take(end)))
                cursor = cursor.copy(offset = cursor.offset + end)
                break
            }
            parts.add(whole)
            space -= size
            cursor = Cursor(cursor.message + 1, 0)
        }
        return batch(parts + input.instructions, cursor)
    }
}

/** 单条消息独占一批仍超限时才切分。分隔符留在前一段，避免丢字或重复。 */
private inline fun splitPoint(text: String, fits: (String) -> Boolean): Int {
    var low = 1
    var high = text.length
    var end = 0
    while (low <= high) {
        val mid = low + (high - low) / 2
        val boundary = if (text[mid - 1].isHighSurrogate()) mid - 1 else mid
        if (fits(text.take(boundary))) {
            end = boundary
            low = mid + 1
        } else high = mid - 1
    }
    if (end == 0) throw ChatFailure("摘要指令与已有摘要占用过多，请换用上下文更长的模型")
    val paragraph = text.lastIndexOf('\n', end - 1)
    if (paragraph >= 0) return paragraph + 1
    for (i in end - 1 downTo 0) if (text[i] in "。！？.!?") return i + 1
    return end
}
