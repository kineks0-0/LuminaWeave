package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptInput
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal fun PromptInput.recentContext() = buildJsonObject {
    if (role != null && settings.character) {
        put("角色", role.title)
        put("场景", role.scenario.take(180))
    }
    putJsonArray("近期对话") {
        for (index in (history.size - 4).coerceAtLeast(0) until history.size) {
            val body = compactText(history[index], promptHistory[index], compactBlocks, placeholder = true)
            if (body.isNotBlank()) addJsonObject {
                put(if (history[index].fromUser) "用户" else "助手", body.takeLast(240))
            }
        }
    }
    put("当前输入", compactText(sent, promptTurn, compactBlocks, placeholder = true).takeLast(1200).ifBlank { "继续对话" })
    put("附带表单", turnData != null || sent?.extension(TurnData) != null)
}

internal data class OpenUIDecision(val include: Boolean, val reason: String, val trace: RequestTrace? = null) {
    fun attach(main: RequestTrace): RequestTrace {
        val overview = Json.parseToJsonElement(main.overview).jsonObject
        val details = buildJsonObject {
            put("uiDecision", reason)
            put("uiIncluded", if (include) "已加入 OpenUI" else "未加入 OpenUI")
        }
        return main.copy(overview = JsonObject(overview + details).toString(), uiDecision = trace)
    }
}

internal suspend fun ChatClient.decideOpenUI(
    input: PromptInput, library: LibraryData, question: String, overrideId: String?, diagnostics: Boolean,
    active: () -> Boolean
): OpenUIDecision {
    var trace: RequestTrace? = null
    val client = if (diagnostics) withDiagnostics { trace = it } else this
    val context = withContext(Dispatchers.Default) { input.recentContext() }
    val task = DecisionTask(context, buildJsonObject { put("useOpenUI", yesNo(question)) })
    val result = client.decide(library, input.scan.chat, TaskModel.OpenUI, task, overrideId, active = active)
        ?: return OpenUIDecision(false, "判断失败或超时", trace)
    val include = result.yes("useOpenUI")
    return OpenUIDecision(include, if (include) "需要界面" else "无需界面", trace)
}
