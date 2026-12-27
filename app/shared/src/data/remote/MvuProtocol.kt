package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.plugins.MvuSyntax
import kotlinx.serialization.json.*

private const val toolName = "mvu_VariableUpdate"
private val toolParameters = Json.parseToJsonElement("""
    {"type":"object","additionalProperties":false,"required":["delta"],"properties":{
        "analysis":{"type":"string"},
        "delta":{"type":"string","description":"MVU JSONPatch array encoded as a JSON string"}
    }}
""")

private val patchSchema = Json.parseToJsonElement("""
    {"type":"object","additionalProperties":false,"required":["analysis","json_patch"],"properties":{
        "analysis":{"type":"string"},
        "json_patch":{"type":"array","items":{
            "type":"object","additionalProperties":false,"required":["op","path"],"properties":{
                "op":{"type":"string","enum":["replace","delta","insert","add","remove","move"]},
                "path":{"type":"string","description":"JSON Pointer"},
                "from":{"type":"string","description":"Source JSON Pointer for move"},
                "value":{"description":"New value for replace, insert, add or numeric change for delta",
                    "anyOf":[{"type":"string"},{"type":"number"},{"type":"boolean"},{"type":"null"},
                        {"type":"object"},{"type":"array","items":{}}]}
            }
        }}
    }}
""")

internal fun JsonObjectBuilder.modelOptions(service: ChatService, model: ChatModel, stream: Boolean) {
    val responses = service.protocol == ServiceProtocol.Responses
    val deepSeek = service.preset == ServicePreset.DeepSeek
    putGeneration(model, service.protocol)
    put("model", model.modelId)
    put("stream", stream)
    if (responses) put("store", false)
    put(when {
        responses -> "max_output_tokens"
        deepSeek -> "max_tokens"
        else -> "max_completion_tokens"
    }, model.maxOutput)
    model.thinking.chatEffort?.let { effort ->
        if (responses) putJsonObject("reasoning") { put("effort", effort.value) }
        else {
            if (deepSeek) putJsonObject("thinking") { put("type", if (effort == Effort.None) "disabled" else "enabled") }
            if (!deepSeek || effort != Effort.None) put("reasoning_effort", effort.value)
        }
    }
}

internal fun mvuRequest(
    service: ChatService, model: ChatModel, parts: List<PromptPart>, format: MvuFormat
): JsonObject = buildJsonObject {
    val responses = service.protocol == ServiceProtocol.Responses
    modelOptions(service, model, stream = false)
    val instruction = when (format) {
        MvuFormat.Tool -> "调用 $toolName，将 MVU JSONPatch 数组编码为 delta 字符串。"
        MvuFormat.Json -> "只返回符合 JSON Schema 的变量更新对象，包含 analysis 和 json_patch。"
        MvuFormat.V4 -> "只返回符合以下结构的 JSON 对象。\n$patchSchema"
        MvuFormat.Text -> error("文本模式使用回复流")
    }
    putJsonArray(if (responses) "input" else "messages") {
        for (part in parts.modelMessages() + PromptPart("user", instruction)) addJsonObject {
            put("role", service.protocol.inputRole(part.role))
            put("content", part.text)
        }
    }
    if (format == MvuFormat.Tool) {
        put("tool_choice", "required")
        putJsonArray("tools") {
            addJsonObject {
                put("type", "function")
                val function = buildJsonObject {
                    put("name", toolName)
                    put("parameters", toolParameters)
                    put("strict", false)
                }
                if (responses) function.forEach { (key, value) -> put(key, value) }
                else put("function", function)
            }
        }
    } else {
        val schema = buildJsonObject {
            put("type", if (format == MvuFormat.V4) "json_object" else "json_schema")
            if (format == MvuFormat.Json) {
                val spec = buildJsonObject {
                    put("name", "mvu_json_patch")
                    put("strict", false)
                    put("schema", patchSchema)
                }
                if (responses) spec.forEach { (key, value) -> put(key, value) }
                else put("json_schema", spec)
            }
        }
        if (responses) putJsonObject("text") { put("format", schema) }
        else put("response_format", schema)
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

private fun invalidUpdate(): Nothing = throw ChatFailure("未收到有效的 MVU 变量更新，请检查应答格式")

private fun String.unfenced() = trim().let {
    if (it.startsWith("```") && it.endsWith("```")) it.substringAfter('\n').removeSuffix("```").trim() else it
}

private suspend fun parsePayload(source: String): JsonElement =
    runCatching { Json.parseToJsonElement(source) }.getOrElse { MvuSyntax.use { payload(source) } }

internal suspend fun mvuResult(protocol: ServiceProtocol, format: MvuFormat, body: JsonObject): String {
    val tool = format == MvuFormat.Tool
    val payload = if (protocol == ServiceProtocol.Responses) {
        if (body.text("status") != "completed") throw ChatFailure("变量解析回复未完成")
        val output = body.getValue("output").jsonArray.map { it.jsonObject }
        if (tool) output.lastOrNull { it.text("type") == "function_call" && it.text("name") == toolName }?.text("arguments")
        else output.filter { it.text("type") == "message" }.flatMap { it.getValue("content").jsonArray }
            .map { it.jsonObject }.filter { it.text("type") == "output_text" }.joinToString("") { it.text("text").orEmpty() }
    } else {
        val choice = body.getValue("choices").jsonArray.first().jsonObject
        if (choice.text("finish_reason") !in listOf("tool_calls", "stop")) throw ChatFailure("变量解析回复未完成")
        val message = choice.getValue("message").jsonObject
        if (tool) message["tool_calls"]?.jsonArray?.mapNotNull { it.jsonObject["function"] as? JsonObject }
            ?.lastOrNull { it.text("name") == toolName }?.text("arguments")
        else message.text("content")
    }
    if (payload.isNullOrBlank()) invalidUpdate()
    val data = parsePayload(payload.unfenced())
    val update = when (data) {
        is JsonArray -> data
        is JsonObject -> data["json_patch"] ?: data["jsonPatch"] ?: data["patch"] ?: data["delta"]
        else -> null
    } ?: invalidUpdate()
    val operations = when (update) {
        is JsonArray -> update
        is JsonPrimitive -> {
            val raw = update.content.unfenced()
            if (tool && raw.startsWith("_.")) return "<UpdateVariable>$raw</UpdateVariable>"
            parsePayload(raw) as? JsonArray ?: invalidUpdate()
        }
        else -> invalidUpdate()
    }
    return "<UpdateVariable><JSONPatch>$operations</JSONPatch></UpdateVariable>"
}
