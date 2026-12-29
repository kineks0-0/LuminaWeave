package io.github.kineks0_0.luminaweave.ui.plugins

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebPreferences

@Composable
internal actual fun WebMonitor(preferences: WebPreferences, developer: Boolean) = Unit

@Composable
internal actual fun WebStatsButton(source: String, fullScreen: Boolean) = Unit

internal actual val supportsWebPanels = false

@Composable
internal actual fun WebPanelScope(settings: TavernWebSettings, content: @Composable () -> Unit) = content()

/** Desktop 调试端显示插件提供的原生布局。 */
@Composable
internal actual fun WebPanel(
    html: String, scripts: Boolean, source: String, click: ((Int) -> Unit)?,
    pageKey: PageKey?, tavern: TavernWebSettings?, bridge: WebBridge?,
    scrolling: Boolean, preloading: Boolean, paused: Boolean, onReady: (() -> Unit)?, fallback: @Composable () -> Unit
) {
    LaunchedEffect(source) { PluginLog.write(source, "桌面端使用原生布局") }
    fallback()
}
