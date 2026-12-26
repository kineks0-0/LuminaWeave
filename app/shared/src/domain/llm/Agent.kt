package io.github.kineks0_0.luminaweave.domain.llm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal data class AgentTool(val name: String, val instruction: String, val parameters: JsonObject)
internal data class AgentCall(
    val name: String, val arguments: JsonObject, val id: String = "",
    val reasoning: String? = null, val responseItems: JsonArray? = null
)
internal data class AgentResult(val call: AgentCall, val output: JsonObject)
internal data class AgentRequest(
    val tool: AgentTool, val context: JsonObject, val previous: List<AgentResult> = emptyList(), val native: Boolean = true
)
internal class ToolsUnsupported : Exception()

internal fun invalidAction(): Nothing = throw ChatFailure("模型返回的操作无效")

// 只接受内置工具使用的对象、字符串、字符串数组和布尔值，所有字段可省略。
private fun JsonObject.checkArguments(schema: JsonObject) {
    val fields = schema.getValue("properties").jsonObject
    for ((key, value) in this) {
        val spec = fields[key]?.jsonObject ?: invalidAction()
        when (spec.getValue("type").jsonPrimitive.content) {
            "string" -> if (value !is JsonPrimitive || !value.isString) invalidAction()
            "array" -> if (value !is JsonArray || value.any { it !is JsonPrimitive || !it.isString }) invalidAction()
            "boolean" -> if (value !is JsonPrimitive || value.isString || value.booleanOrNull == null) invalidAction()
            "object" -> (value as? JsonObject ?: invalidAction()).checkArguments(spec)
            else -> invalidAction()
        }
    }
}

internal suspend fun ChatClient.runAgent(
    service: ChatService, model: ChatModel, tool: AgentTool, context: JsonObject,
    previous: () -> List<AgentResult> = { emptyList() }, execute: suspend (JsonObject) -> JsonObject
): List<AgentResult> {
    if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
    if (service.protocol !in ServiceProtocol.chatProtocols || !model.modalities.chat) throw ChatFailure("请选择文本生成模型")
    val request = AgentRequest(tool, context, previous(), model.modelId !in service.jsonOnlyModels)
    val calls = try {
        agent(service, model, request)
    } catch (e: ToolsUnsupported) {
        currentCoroutineContext().ensureActive()
        if (!request.native) throw e
        service.jsonOnlyModels.add(model.modelId)
        agent(service, model, request.copy(previous = previous(), native = false))
    }
    currentCoroutineContext().ensureActive()
    for (call in calls) {
        if (call.name != tool.name) invalidAction()
        call.arguments.checkArguments(tool.parameters)
    }
    return calls.map { AgentResult(it, execute(it.arguments)) }
}
