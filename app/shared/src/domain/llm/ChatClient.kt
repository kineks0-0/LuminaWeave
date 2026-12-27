package io.github.kineks0_0.luminaweave.domain.llm

import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.serialization.json.JsonObject

internal enum class MvuFormat(val label: String) {
    Text("聊天消息"), Tool("工具调用"), Json("格式化输出"), V4("格式化输出（v4 兼容）")
}

internal interface TaskChatClient : ChatClient {
    fun withTask(purpose: String): ChatClient
}

internal fun ChatClient.forTask(purpose: String) = (this as? TaskChatClient)?.withTask(purpose) ?: this

internal interface ChatClient {
    fun withDiagnostics(report: (RequestTrace) -> Unit): ChatClient = this

    suspend fun models(service: ChatService): List<ListedModel>

    suspend fun describeImages(service: ChatService, model: ChatModel, instruction: String, images: List<ByteArray>): String =
        throw ChatFailure("不支持图片识别")

    suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): List<AgentCall> =
        throw ChatFailure("不支持工具请求")

    suspend fun decisions(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject =
        throw ChatFailure("不支持判断请求")

    suspend fun mvu(service: ChatService, model: ChatModel, parts: List<PromptPart>, format: MvuFormat): String {
        val output = StringBuilder()
        stream(service, model, parts, retries = 0, onSent = {}, onText = { output.append(it) },
            effort = model.thinking.chatEffort)
        return output.toString()
    }

    suspend fun stream(
        service: ChatService,
        model: ChatModel,
        parts: List<PromptPart>,
        retries: Int,
        onSent: () -> Unit,
        onText: (String) -> Unit,
        effort: Effort? = null,
        onReasoning: ((String) -> Unit)? = null
    ): Int?
}

internal class ChatFailure(
    val hint: String, val transient: Boolean = false, val overLimit: Boolean = false, val retryAfterSeconds: Long? = null
) : Exception(hint)
