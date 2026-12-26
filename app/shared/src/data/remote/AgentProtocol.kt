package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlinx.serialization.json.*

internal fun agentRequest(service: ChatService, model: ChatModel, request: AgentRequest) = buildJsonObject {
    modelOptions(service, model, stream = request.native)
    val responses = service.protocol == ServiceProtocol.Responses
    val tool = request.tool
    fun function(args: JsonObject? = null) = buildJsonObject {
        put("name", tool.name)
        if (args != null) put("arguments", args.toString()) else {
            put("parameters", tool.parameters)
            put("strict", false)
        }
    }
    if (request.native) putJsonArray("tools") {
        addJsonObject {
            put("type", "function")
            if (responses) function().forEach { (k, v) -> put(k, v) } else put("function", function())
        }
    }
    putJsonArray(if (responses) "input" else "messages") {
        fun message(role: String, text: String) = addJsonObject {
            put("role", service.protocol.inputRole(role))
            put("content", text)
        }
        val format = if (request.native) "用 ${tool.name} 提交结果。" else
            "只输出一个 JSON 对象，结构遵循此 JSON Schema，不加解释。\n${tool.parameters}"
        message("system", tool.instruction + "\n" + format)
        message("user", request.context.toString())
        val previous = request.previous
        if (previous.isEmpty()) return@putJsonArray
        if (!request.native) {
            message("user", buildJsonArray {
                for ((call, output) in previous) addJsonObject {
                    put("查询", call.arguments)
                    put("结果", output)
                }
            }.toString())
        } else if (responses) {
            // store=false 时，按原顺序回传本轮所有输出项，包括推理项与函数调用。
            (previous.first().call.responseItems ?: invalidAction()).forEach { add(it) }
            for ((call, output) in previous) {
                addJsonObject {
                    put("type", "function_call_output")
                    put("call_id", call.id)
                    put("output", output.toString())
                }
            }
        } else {
            addJsonObject {
                put("role", "assistant")
                previous.first().call.reasoning?.let { put("reasoning_content", it) }
                putJsonArray("tool_calls") {
                    for ((call) in previous) addJsonObject {
                        put("id", call.id)
                        put("type", "function")
                        put("function", function(call.arguments))
                    }
                }
            }
            for ((call, output) in previous) addJsonObject {
                put("role", "tool")
                put("tool_call_id", call.id)
                put("content", output.toString())
            }
        }
        message("user", "根据结果做最后一次复查，仅补查缺少的信息，无需再查时提交空对象。")
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun String.asObject() = Json.parseToJsonElement(this).jsonObject

private const val toolFeature = """(?:tools|tool_choice|tool calling|tool calls|tool use|function calling)"""
private val capabilityError = Regex(
    """\b(?:not support|unsupported|unknown parameter|unrecognized request argument(?: supplied)?|no endpoints found that support)""" +
        """(?: parameter)?[:\s]+(?:the )?$toolFeature(?:[.,;:]\s|\.$|$|\s+(?:for|on|with|in|by)\b)""" +
        """|\b$toolFeature (?:is |are )?(?:not supported|unsupported|not available|not allowed)\b""" +
        """|不支持\s*(?:工具调用|函数调用|$toolFeature)|(?:工具调用|函数调用)\s*不支持"""
)

internal fun toolsUnsupported(status: Int?, body: String): Boolean {
    if (status !in listOf(400, 404, 422, 501)) return false
    val error = runCatching { body.asObject()["error"] as? JsonObject }.getOrNull()
    val message = (error?.text("message") ?: body).lowercase().trim()
        .replace("'", "").replace("\"", "").replace("`", "")
    val param = error?.text("param")
    if (param != null && param !in setOf("tools", "tool_choice")) return false
    if ("tools[" in message || "schema" in message || "strict" in message) return false
    if (param != null && (error.text("code") in setOf("unsupported_parameter", "unknown_parameter") ||
            message in setOf("not supported", "unsupported", "not available", "not allowed", "不支持"))) return true
    return capabilityError.containsMatchIn(message)
}

private class PendingCall {
    var id = ""
    var name = ""
    val args = StringBuilder()
}

internal fun agentReply(protocol: ServiceProtocol, request: AgentRequest, body: String): List<AgentCall> {
    val responses = protocol == ServiceProtocol.Responses
    val pending = mutableMapOf<Int, PendingCall>()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    var responseItems: JsonArray? = null
    var finished = false
    fun read(event: JsonObject) {
        if (responses) {
            val response = (event["response"] as? JsonObject) ?: event
            if (response.text("status") != "completed") return
            finished = true
            val output = response.getValue("output").jsonArray
            responseItems = output
            for ((index, element) in output.withIndex()) {
                val item = element.jsonObject
                when (item.text("type")) {
                    "function_call" -> pending[index] = PendingCall().apply {
                        id = item.text("call_id").orEmpty()
                        name = item.text("name").orEmpty()
                        args.append(item.text("arguments").orEmpty())
                    }
                    "message" -> for (part in item.getValue("content").jsonArray) {
                        if (part.jsonObject.text("type") == "output_text") text.append(part.jsonObject.text("text").orEmpty())
                    }
                }
            }
        } else {
            val choice = event.getValue("choices").jsonArray.firstOrNull()?.jsonObject ?: return
            val delta = (choice["delta"] ?: choice["message"])?.jsonObject
            delta?.text("content")?.let { text.append(it) }
            delta?.text("reasoning_content")?.let { reasoning.append(it) }
            val calls = delta?.get("tool_calls") as? JsonArray
            calls?.forEachIndexed { index, element ->
                val part = element.jsonObject
                val call = pending.getOrPut(part.text("index")?.toInt() ?: index) { PendingCall() }
                part.text("id")?.let { call.id = it }
                val fn = part["function"]?.jsonObject
                fn?.text("name")?.let { call.name = it }
                fn?.text("arguments")?.let { call.args.append(it) }
            }
            finished = finished || choice.text("finish_reason") in listOf("stop", "tool_calls")
        }
    }
    if (body.trimStart().startsWith("{")) read(body.asObject())
    else for (line in body.lineSequence()) {
        if (!line.startsWith("data:")) continue
        val data = line.substringAfter(':').trim()
        if (data.isNotEmpty() && data != "[DONE]") read(data.asObject())
    }
    if (!finished) throw ChatFailure("模型回复不完整")
    if (!request.native) {
        val raw = text.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```")
        return listOf(AgentCall(request.tool.name, raw.asObject()))
    }
    return pending.values.map {
        if (it.id.isBlank()) invalidAction()
        AgentCall(it.name, it.args.toString().asObject(), it.id, reasoning.toString().ifEmpty { null }, responseItems)
    }
}
