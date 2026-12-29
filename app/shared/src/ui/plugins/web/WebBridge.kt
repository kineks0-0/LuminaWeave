package io.github.kineks0_0.luminaweave.ui.plugins.web

import androidx.compose.runtime.*
import androidx.compose.ui.unit.IntRect
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSnapshot
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPerformance
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreview
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay

internal data class TavernWebSettings(
    val height: IntRange?, val restrictNetwork: Boolean, val session: TavernSession? = null,
    val dependencies: Set<WebDependency> = WebDependency.entries.toSet(),
    val performance: WebPerformance = WebPerformance(),
    val preview: WebPreview = WebPreview(),
    val keepLatestLimit: Int? = null
) {
    val visiblePages = mutableStateMapOf<Pair<Int, Int>, MessageDisplay.Prepared>()
    var hasPages by mutableStateOf(false)
}

internal class WebBridge(
    val script: String, val data: TavernSnapshot, val background: Boolean = false,
    val message: ChatMessage? = null, val pageIndex: Int = 0, val onBounds: ((IntRect) -> Unit)? = null, val action: (String) -> Unit
)

internal val LocalTavernWeb = staticCompositionLocalOf { TavernWebSettings(null, true) }
