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
        val format = when {
            !request.native -> tool.jsonInstruction
            tool.conversational -> "讨论或追问时直接回复文字。提出修改时调用 ${tool.name}。"
            else -> "用 ${tool.name} 提交结果。"
        }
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
private fun String.objectOrNull() = try {
    asObject()
} catch (_: IllegalArgumentException) {
    null
}

private fun AgentTool.textReply(content: String): AgentReply {
    val raw = content.removeSurrounding("```json", "```").removeSurrounding("```").trim()
    if (raw.isEmpty()) invalidAction("模型没有返回内容")
    if (conversational && !raw.startsWith('{')) return AgentReply(text = content)
    val args = raw.objectOrNull()
    if (conversational) {
        // 仅把工具参数或漏写外层结构的角色字段视为指令，保留讨论中展示的其他 JSON。
        val command = when {
            args != null -> args.isEmpty() || args.keys.any { it in textCommandKeys }
            raw.substringAfterLast('}', "").isNotBlank() -> false
            else -> raw.substringBefore(':').drop(1).trim().removeSurrounding("\"") in textCommandKeys
        }
        if (!command) return AgentReply(text = content)
    }
    return AgentReply(listOf(AgentCall(name, args ?: invalidAction("模型返回的 JSON 指令不完整或格式错误"))))
}

private const val toolFeature = """(?:tools|tool_choice|tool calling|tool calls|tool use|function calling)"""
private val capabilityError = Regex(
    """\b(?:not support|unsupported|unknown parameter|unrecognized request argument(?: supplied)?|no endpoints found that support)""" +
        """(?: parameter)?[:\s]+(?:the )?$toolFeature(?:[.,;:]\s|\.$|$|\s+(?:for|on|with|in|by)\b)""" +
        """|\b$toolFeature (?:is |are )?(?:not supported|unsupported|not available|not allowed)\b""" +
        """|不支持\s*(?:工具调用|函数调用|$toolFeature)|(?:工具调用|函数调用)\s*不支持"""
)

internal fun toolsUnsupported(status: Int?, body: String): Boolean {
    if (status !in listOf(400, 404, 422, 501)) return false
    val error = body.objectOrNull()?.get("error") as? JsonObject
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

internal fun agentReply(protocol: ServiceProtocol, request: AgentRequest, body: String): AgentReply {
    val responses = protocol == ServiceProtocol.Responses
    val pending = mutableMapOf<Int, PendingCall>()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    var responseItems: JsonArray? = null
    var finishReason: String? = null
    var malformedCalls = false
    fun read(event: JsonObject) {
        if ((event["error"] ?: JsonNull) != JsonNull || event.text("type") in listOf("error", "response.failed"))
            throw ChatFailure("模型服务返回错误")
        if (responses) {
            val response = (event["response"] as? JsonObject) ?: event
            if (response.text("status") != "completed") return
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
                        when (part.jsonObject.text("type")) {
                            "output_text" -> text.append(part.jsonObject.text("text").orEmpty())
                            "refusal" -> throw ChatFailure("模型拒绝了本次请求")
                        }
                    }
                }
            }
        } else {
            val choice = event.getValue("choices").jsonArray.firstOrNull()?.jsonObject ?: return
            val delta = (choice["delta"] ?: choice["message"]) as? JsonObject
            if (!delta?.text("refusal").isNullOrBlank()) throw ChatFailure("模型拒绝了本次请求")
            delta?.text("content")?.let { text.append(it) }
            delta?.text("reasoning_content")?.let { reasoning.append(it) }
            val calls = delta?.get("tool_calls")
            if (calls != null && calls != JsonNull && calls !is JsonArray) malformedCalls = true
            (calls as? JsonArray)?.forEachIndexed { index, part ->
                if (part !is JsonObject) {
                    malformedCalls = true
                    return@forEachIndexed
                }
                val call = pending.getOrPut(part.text("index")?.toIntOrNull() ?: index) { PendingCall() }
                part.text("id")?.let { call.id = it }
                val fn = part["function"] as? JsonObject
                fn?.text("name")?.let { call.name = it }
                fn?.text("arguments")?.let { call.args.append(it) }
            }
            choice.text("finish_reason")?.let { finishReason = it }
        }
    }
    if (body.trimStart().startsWith("{")) read(body.asObject())
    else for (line in body.lineSequence()) {
        if (!line.startsWith("data:")) continue
        val data = line.substringAfter(':').trim()
        if (data.isNotEmpty() && data != "[DONE]") read(data.asObject())
    }
    if (responseItems == null && finishReason !in listOf("stop", "tool_calls")) throw ChatFailure("模型回复不完整")
    if (malformedCalls || (finishReason == "tool_calls" && pending.isEmpty())) invalidAction("工具调用格式不正确")
    val content = text.toString().trim()
    val readText = if (request.tool.conversational) pending.isEmpty() else !request.native
    if (readText) {
        return request.tool.textReply(content)
    }
    val calls = pending.values.map {
        if (it.id.isBlank()) invalidAction("工具调用缺少标识")
        val args = it.args.toString().objectOrNull() ?: invalidAction("工具参数不是有效的 JSON 对象")
        AgentCall(it.name, args, it.id, reasoning.toString().ifEmpty { null }, responseItems)
    }
    return AgentReply(calls, content)
}
