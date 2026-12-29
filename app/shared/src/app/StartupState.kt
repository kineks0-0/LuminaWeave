package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.database.errorTrace

internal sealed interface StartupState {
    data object Loading : StartupState
    data object DisplayReady : StartupState
    data object Ready : StartupState
    class Failed(val message: String, error: Throwable) : StartupState {
        val details = "$message\n${error.errorTrace()}"
        var busy by mutableStateOf(false)
        var notice by mutableStateOf<String?>(null)
        var restored by mutableStateOf(false)
    }
}
