package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.sdk.ContextMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

private const val MessageSummary = "host:message-summary"

private fun ChatMessage.summary(body: String): String? {
    val saved = extension(MessageSummary) ?: return null
    val data = Json.parseToJsonElement(saved).jsonObject
    if (body != (data["input"]?.jsonPrimitive?.content ?: text)) return null
    return data.getValue("text").jsonPrimitive.content
}

internal fun MessageContext.recent(recent: Int): List<ContextMessage> =
    visible.takeLast(recent).mapNotNull { index ->
        val message = path[index]
        if (message.interrupted) return@mapNotNull null
        val text = compact(index).takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val summary = message.summary(text)
        ContextMessage(message.id, message.contentRevision, message.fromUser, summary ?: text, summary != null)
    }

private val instructions = PromptPart("system", """
    逐条概括给定消息，每条一句短句，保留人名、地点、决定和选项顺序。不要续写或把提议当成已发生的事实。
    只返回一个 JSON 对象，键为原消息 ID，值为该条摘要，例如 {"12":"阿遥约我周日去东码头。"}。
""".trimIndent(), "单条摘要")

/** 普通读取只复用已有结果。多个插件请求同一范围时，后到的请求在拿到锁后重新检查缺项。 */
internal class MessageSummaries(private val chat: Conversation, private val client: ChatClient) {
    private val lock = Mutex()

    suspend fun generate(
        branch: Branch, path: List<ChatMessage>, recent: Int, allowed: () -> Boolean
    ): List<ContextMessage> = lock.withLock {
        fun current(): MessageContext {
            check(allowed() && branch in chat.branches && path.indices.all {
                val message = branch.messages.getOrNull(it)
                message?.id == path[it].id && message.contentRevision == path[it].contentRevision
            }) { "插件权限或对话已变化" }
            return chat.messageContext(branch.messages.take(path.size), branch)
        }
        val input = current().recent(recent)
        val missing = input.filterNot { it.summarized }
        if (missing.isEmpty()) return@withLock input
        val model = chat.memory.model ?: throw ChatFailure("请先配置记忆压缩模型")
        val service = chat.library.services[model.serviceId]?.takeUnless { it.needsKey } ?: throw ChatFailure("请检查模型服务")
        val rows = missing.map {
            val role = if (it.fromUser) "用户" else "角色"
            PromptPart("user", "[${it.id}] $role\n${it.text}", "消息 ${it.id}")
        }
        val capacity = (model.maxOutput / 64).coerceAtLeast(1)
        val positions = path.indices.associateBy { path[it].id }
        var next = 0
        while (next < missing.size) {
            val start = next
            val parts = mutableListOf(instructions)
            while (next < rows.size && next - start < capacity) {
                if (countInput(model, parts + rows[next]).total > model.inputLimit) break
                parts.add(rows[next++])
            }
            if (start == next) throw ChatFailure("单条消息超出摘要模型输入预算")
            val before = current()
            val batch = missing.subList(start, next)
            check(batch.all { before.compact(positions.getValue(it.id)) == it.text }) { "提示词已变化" }
            val output = StringBuilder()
            client.forTask("单条摘要").stream(service, model, parts, retries = 0, onSent = {}, onText = { output.append(it) },
                effort = model.thinking.compressionEffort)
            currentCoroutineContext().ensureActive()
            val data = runCatching { Json.parseToJsonElement(output.toString().trim().removeSurrounding("```json", "```")).jsonObject }
                .getOrNull() ?: throw ChatFailure("摘要模型未返回有效的消息摘要")
            val latest = current()
            for (row in batch) {
                val value = data[row.id.toString()] as? JsonPrimitive ?: continue
                if (!value.isString || value.content.isBlank()) continue
                val index = positions.getValue(row.id)
                if (!allowed() || row.text != latest.compact(index)) continue
                val payload = buildJsonObject {
                    put("text", value.content.trim())
                    if (row.text != path[index].text) put("input", row.text)
                }
                if (!chat.saveExtension(row.id, MessageSummary, MessageExtension(row.revision, payload.toString())))
                    throw ChatFailure("单条摘要保存失败")
            }
        }
        current().recent(recent)
    }
}
