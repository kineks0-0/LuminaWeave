package io.github.kineks0_0.luminaweave.domain.llm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal data class AgentTool(
    val name: String, val instruction: String, val parameters: JsonObject,
    val textCommandKeys: Set<String> = emptySet(),
    val jsonInstruction: String = "只输出一个 JSON 对象，结构遵循此 JSON Schema，不加解释。\n$parameters"
) {
    val conversational get() = textCommandKeys.isNotEmpty()
}
internal data class AgentCall(
    val name: String, val arguments: JsonObject, val id: String = "",
    val reasoning: String? = null, val responseItems: JsonArray? = null
)
internal data class AgentReply(val calls: List<AgentCall> = emptyList(), val text: String = "")
internal data class AgentResult(val call: AgentCall, val output: JsonObject)
internal data class AgentRequest(
    val tool: AgentTool, val context: JsonObject, val previous: List<AgentResult> = emptyList(), val native: Boolean = true
)
internal class ToolsUnsupported : Exception()

private class InvalidAction(hint: String) : ChatFailure(hint)
internal fun invalidAction(hint: String = "模型返回的操作无效"): Nothing = throw InvalidAction(hint)

// 只接受内置工具使用的对象、字符串、字符串数组和布尔值，所有字段可省略。
private fun JsonObject.checkArguments(schema: JsonObject) {
    val fields = schema.getValue("properties").jsonObject
    for ((key, value) in this) {
        val spec = fields[key]?.jsonObject ?: invalidAction("模型返回了不支持的字段")
        when (spec.getValue("type").jsonPrimitive.content) {
            "string" -> if (value !is JsonPrimitive || !value.isString) invalidAction("模型返回的字段应为文本")
            "array" -> if (value !is JsonArray || value.any { it !is JsonPrimitive || !it.isString }) invalidAction()
            "boolean" -> if (value !is JsonPrimitive || value.isString || value.booleanOrNull == null) invalidAction()
            "object" -> (value as? JsonObject ?: invalidAction("模型返回的字段应为对象")).checkArguments(spec)
            else -> invalidAction()
        }
    }
}

internal suspend fun ChatClient.runAgent(
    service: ChatService, model: ChatModel, tool: AgentTool, context: JsonObject,
    previous: () -> List<AgentResult> = { emptyList() }, execute: suspend (JsonObject) -> JsonObject
): List<AgentResult> {
    val calls = requestAgent(service, model, tool, context, previous) { it.calls }
    return calls.map { AgentResult(it, execute(it.arguments)) }
}

internal suspend fun <T> ChatClient.requestAgent(
    service: ChatService, model: ChatModel, tool: AgentTool, context: JsonObject,
    previous: () -> List<AgentResult> = { emptyList() }, accept: (AgentReply) -> T
): T {
    if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
    if (service.protocol !in ServiceProtocol.chatProtocols || !model.modalities.chat) throw ChatFailure("请选择文本生成模型")
    suspend fun attempt(native: Boolean): T {
        currentCoroutineContext().ensureActive()
        val reply = agent(service, model, AgentRequest(tool, context, previous(), native))
        currentCoroutineContext().ensureActive()
        for (call in reply.calls) {
            if (call.name != tool.name) invalidAction("模型调用了未知工具")
            call.arguments.checkArguments(tool.parameters)
        }
        return accept(reply)
    }
    val native = model.modelId !in service.jsonOnlyModels
    try {
        return attempt(native)
    } catch (e: ToolsUnsupported) {
        currentCoroutineContext().ensureActive()
        if (!native) throw e
        service.jsonOnlyModels.add(model.modelId)
    } catch (e: InvalidAction) {
        if (!tool.conversational) throw e
    }
    // 协议回退和格式重试共用一次机会，格式错误不改变模型能力记录。
    return attempt(false)
}
