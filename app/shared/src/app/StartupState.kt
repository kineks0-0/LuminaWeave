package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*

internal sealed interface StartupState {
    data object Loading : StartupState
    data object DisplayReady : StartupState
    data object Ready : StartupState
    class Failed(val message: String, error: Throwable) : StartupState {
        private val cause = generateSequence(error) { it.cause }.last()
        // 解析异常的消息可能包含整段聊天或模型配置。只复制类型和调用位置。
        val details = (listOf(message, cause.javaClass.name) + cause.stackTrace.take(12)).joinToString("\n")
        var busy by mutableStateOf(false)
        var notice by mutableStateOf<String?>(null)
        var restored by mutableStateOf(false)
    }
}
