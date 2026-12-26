package io.github.kineks0_0.luminaweave.domain.llm

import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal enum class DecisionMode { auto, decision, llm }

internal fun yesNo(instructions: String) = buildJsonObject {
    put("type", "noul")
    put("instructions", instructions)
}

internal data class DecisionTask(
    val state: JsonElement, val questions: JsonObject, val mode: DecisionMode = DecisionMode.auto
) {
    init {
        require(questions.isNotEmpty())
        for ((key, value) in questions) {
            val question = value.jsonObject
            require(key.isNotBlank() && question.getValue("instructions").jsonPrimitive.content.isNotBlank())
            when (question.getValue("type").jsonPrimitive.content) {
                "noul" -> Unit
                "choice" -> require(question.getValue("criteria").jsonObject.isNotEmpty())
                "score" -> require(question.getValue("criteria").jsonArray.size in 2..10)
                else -> error("不支持的判断题型")
            }
        }
    }

    fun supportedBy(protocol: ServiceProtocol): Boolean = when (protocol) {
        ServiceProtocol.SystemOne -> questions.values.none {
            val q = it.jsonObject
            q["type"] == JsonPrimitive("choice") && q.getValue("criteria").jsonObject.size > 255
        }
        else -> true
    }

    // 服务返回每题的概率或选项，LLM 直接回答布尔值、选项键或分数。
    fun decode(raw: JsonObject, source: DecisionMode): DecisionResult {
        val probabilities = mutableMapOf<String, Double>()
        val answers = buildJsonObject {
            for ((key, value) in questions) {
                val q = value.jsonObject
                val type = q.getValue("type").jsonPrimitive.content
                val item = raw.getValue(key)
                val answer = if (source == DecisionMode.llm) item.jsonPrimitive
                    else item.jsonObject.getValue(type).jsonPrimitive
                when (type) {
                    "noul" -> {
                        require(!answer.isString)
                        if (source == DecisionMode.llm) put(key, answer.boolean)
                        else {
                            val p = answer.double
                            require(p in 0.0..1.0)
                            probabilities[key] = p
                            put(key, p > 0.5)
                        }
                    }
                    "choice" -> {
                        require(answer.isString && answer.content in q.getValue("criteria").jsonObject)
                        put(key, answer)
                    }
                    "score" -> {
                        val last = q.getValue("criteria").jsonArray.lastIndex
                        require(!answer.isString && answer.double in 0.0..last.toDouble())
                        put(key, answer)
                    }
                }
            }
        }
        return DecisionResult(source, answers, probabilities)
    }
}

internal data class DecisionResult(
    val source: DecisionMode, val answers: JsonObject, val probabilities: Map<String, Double>
) {
    fun yes(id: String) = answers[id] == JsonPrimitive(true)
}

private suspend fun ChatClient.judgeText(service: ChatService, model: ChatModel, task: DecisionTask): JsonObject {
    val prompt = """
        仅根据输入判断下列问题，不续写。只输出 JSON 对象，键为问题 ID，值直接使用答案。
        noul 用布尔值，choice 用 criteria 中的选项键，score 用从 0 开始的等级下标。
        ${task.questions}
    """.trimIndent()
    val parts = listOf(PromptPart("system", prompt), PromptPart("user", task.state.toString()))
    val output = StringBuilder()
    val limit = minOf(model.maxOutput, 64 * task.questions.size)
    stream(service, model.copy(maxOutput = limit), parts, retries = 0, onSent = {}, onText = { output.append(it) },
        effort = Effort.None.takeIf { it in model.thinking.levels })
    return Json.parseToJsonElement(output.toString()).jsonObject
}

internal suspend fun ChatClient.decide(
    library: LibraryData, chat: Int, use: TaskModel, task: DecisionTask, overrideId: String? = null,
    timeoutMs: Long = 6000, active: () -> Boolean = { true }
): DecisionResult? = withTimeoutOrNull(timeoutMs) {
    val chosen = overrideId ?: library.models[use.slot]
    val selected = library.configs[chosen]
    val forcedText = selected?.modalities?.chat == true && !selected.modalities.decisions
    val judge = if (task.mode == DecisionMode.decision && forcedText) library.configs[library.models[TaskModel.Decision.slot]]
        else library.configs[chosen ?: library.models[TaskModel.Decision.slot]]
    val text = library.fastModel(chat, if (forcedText) chosen else library.models[TaskModel.Fallback.slot])

    suspend fun attempt(model: ChatModel?, source: DecisionMode): DecisionResult? {
        model ?: return null
        val service = library.services[model.serviceId]?.takeUnless { it.needsKey } ?: return null
        if (!active() || source == DecisionMode.decision && !task.supportedBy(service.protocol)) return null
        return try {
            val client = forTask("${use.label}判断")
            val raw = if (source == DecisionMode.decision) client.decisions(service, model, task)
                else client.judgeText(service, model, task)
            task.decode(raw, source)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    if (chosen != null && selected == null) return@withTimeoutOrNull null
    if (task.mode != DecisionMode.llm && judge?.modalities?.decisions == true) {
        val budget = if (task.mode == DecisionMode.auto && text != null) timeoutMs / 2 else timeoutMs
        val result = withTimeoutOrNull(budget) { attempt(judge, DecisionMode.decision) }
        if (result != null) return@withTimeoutOrNull result
    }
    if (task.mode == DecisionMode.decision) null else attempt(text, DecisionMode.llm)
}
