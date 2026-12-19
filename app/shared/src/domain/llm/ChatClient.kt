package io.github.kineks0_0.luminaweave.domain.llm

import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart

/** 只暴露模型列表与回复流，各服务的请求格式和鉴权由实现处理。 */
internal interface ChatClient {
    fun withDiagnostics(report: (RequestTrace) -> Unit): ChatClient = this

    suspend fun models(service: ChatService): List<ListedModel>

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

internal class ChatFailure(val hint: String, val transient: Boolean = false, val overLimit: Boolean = false) : Exception(hint)
