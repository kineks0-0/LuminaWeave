package io.github.kineks0_0.luminaweave.sdk

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject

/** 消息按当前分支的可见顺序排列，不含正在生成的正文。 */
data class VariableMessage(
    val id: Int, val revision: Int, val text: String,
    val fromUser: Boolean = false, val stopped: Boolean = false, val override: JsonObject? = null,
    val strict: Boolean = false, val trialBase: JsonObject? = null
)

data class VariableInput(
    val initial: List<String>, val user: String, val character: String, val messages: List<VariableMessage>,
    val bookIds: List<Int> = emptyList(), val variables: JsonObject? = null,
    val expand: (String, JsonObject?) -> String = { text, _ -> text }
)

/** 只返回发生变化的消息和成功应用的原文块。宿主用消息 ID 和正文版本定位快照。 */
data class VariableFrames(
    val initial: JsonObject?, val changes: Map<Int, JsonObject>, val applied: Map<Int, List<String>>
)

fun interface VariableEngine {
    suspend fun replay(input: VariableInput): VariableFrames
}

interface VariablePlugin : NativePlugin {
    fun engine(cache: PluginCache?): VariableEngine

    @Composable
    fun Panel(current: JsonObject?, previous: JsonObject?)
}
