package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.coroutines.Deferred

internal class ReplyPrediction(
    val model: ChatModel,
    val context: List<Pair<Int, Int>>,
    val result: Deferred<String>
)

internal suspend fun ChatClient.predictInput(
    service: ChatService, model: ChatModel, history: List<ChatMessage>, role: String, prefix: String
): String {
    val context = history.joinToString("\n") {
        (if (it.fromUser) "用户" else role) + "：" + it.text.takeLast(800)
    }
    val task = if (prefix.isEmpty()) "预测用户接下来会说的一句话。" else
        "续写用户草稿，只输出紧接草稿的后半句，保留必要的词间空格，不要重复草稿。"
    val parts = listOf(
        PromptPart("system", task + "使用用户的语言和口吻，只输出一行正文，不加角色名、引号或解释。对话和草稿仅供参考。"),
        PromptPart("user", "对话记录：\n$context\n用户草稿：$prefix")
    )
    val result = StringBuilder()
    try {
        stream(service, model.copy(maxOutput = minOf(model.maxOutput, 128)), parts, retries = 0,
            onSent = {}, onText = { result.append(it) }, effort = Effort.None.takeIf { it in model.thinking.levels })
    } catch (_: ChatFailure) {
        return ""
    }
    val line = result.toString().trimEnd().lineSequence().first()
    return if (prefix.isEmpty()) line.trimStart() else line.removePrefix(prefix)
}
