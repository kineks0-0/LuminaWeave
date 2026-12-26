package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ReplyPrediction(
    val service: ChatService,
    val model: ChatModel,
    val presetId: String,
    val instructions: List<PromptPart>,
    val context: List<Pair<Int, String>>,
    val result: Deferred<String>
)

internal fun List<PromptBlock>.predictionInstructions() = filter { it.enabled && it.text.isNotBlank() }.map {
    PromptPart(it.messageRole(false).wire, it.text, it.title)
}

internal fun predictionParts(
    instructions: List<PromptPart>, history: List<ChatMessage>, role: String, prefix: String
): List<PromptPart> {
    if (instructions.isEmpty()) return emptyList()
    val context = history.joinToString("\n") {
        (if (it.fromUser) "用户" else role) + "：" + it.text.takeLast(800)
    }
    return instructions + PromptPart("user", "对话记录：\n$context\n用户草稿：$prefix", "对话记录与草稿")
}

internal suspend fun ChatClient.predictInput(
    service: ChatService, model: ChatModel, parts: List<PromptPart>, prefix: String
): String = withContext(Dispatchers.IO) {
    if (service.needsKey) return@withContext ""
    val result = StringBuilder()
    try {
        forTask("输入预测").stream(service, model.copy(maxOutput = minOf(model.maxOutput, 128)), parts, retries = 0,
            onSent = {}, onText = { result.append(it) }, effort = Effort.None.takeIf { it in model.thinking.levels })
    } catch (_: ChatFailure) {
        return@withContext ""
    }
    val line = result.toString().trimEnd().lineSequence().first()
    if (prefix.isEmpty()) line.trimStart() else line.removePrefix(prefix)
}
