package io.github.kineks0_0.luminaweave.app

internal sealed interface StartupState {
    data object Loading : StartupState
    data object DisplayReady : StartupState
    data object Ready : StartupState
    data class Failed(val message: String) : StartupState
}
