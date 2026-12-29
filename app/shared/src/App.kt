package io.github.kineks0_0.luminaweave

import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import io.github.kineks0_0.luminaweave.ui.chat.components.message.LocalSmoothStreaming
import io.github.kineks0_0.luminaweave.ui.chat.components.message.LocalStreamingFollow
import io.github.kineks0_0.luminaweave.ui.render.LocalMarkdownImages
import io.github.kineks0_0.luminaweave.ui.render.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.render.animation.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.theme.AppIcons
import io.github.kineks0_0.luminaweave.ui.theme.StyleColors
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.ui.settings.appVersionName
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.LiveGeneration
import io.github.kineks0_0.luminaweave.app.StartupState
import coil3.compose.LocalPlatformContext
import io.github.kineks0_0.luminaweave.data.local.library.libraryImageLoader
import io.github.kineks0_0.luminaweave.data.local.database.chatStoreFactory
import io.github.kineks0_0.luminaweave.ui.AppContent
import io.github.kineks0_0.luminaweave.ui.StartupRecoveryScreen
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import io.github.kineks0_0.luminaweave.ui.theme.LocalCompactLayout
import org.jetbrains.compose.reload.DevelopmentEntryPoint

@Composable
@DevelopmentEntryPoint
fun App() = LuminaApp()

@Composable
fun LuminaApp(
    showWelcome: Boolean = true, databasePath: String? = null,
    cacheDirectory: java.io.File? = null,
    recoveryActions: (@Composable () -> Unit)? = null,
    beginModelTask: (() -> () -> Unit)? = null,
    beginLiveGeneration: ((LiveGeneration) -> (Boolean) -> Unit)? = null,
    notificationChatId: Int? = null, onNotificationHandled: () -> Unit = {},
    onReady: () -> Unit = {},
    onDarkThemeChanged: (Boolean) -> Unit = {}, onStatusBarIconsChanged: (Boolean?) -> Unit = {},
    onWelcomeClosed: () -> Unit = {}
) {
    val createStore = chatStoreFactory()
    val system = LocalDensity.current
    var generation by rememberSaveable { mutableIntStateOf(0) }
    val owner = key(generation) { rememberViewModelStoreOwner() }
    val state = viewModel(viewModelStoreOwner = owner) {
        val store = databasePath?.let(createStore)
        databasePath?.let { Tokenizers.configure(java.io.File(it).resolveSibling("tokenizers")) }
        AppState(showWelcome, store, requestDirectory = cacheDirectory?.resolve("model-requests")).also { app ->
            app.viewModelScope.launch { app.restore() }
            if (store != null) app.viewModelScope.launch(Dispatchers.Default) { AppIcons.preload(system) }
        }
    }
    val context = LocalPlatformContext.current
    val images = remember(context) { lazy { libraryImageLoader(context) } }
    DisposableEffect(images) { onDispose { if (images.isInitialized()) images.value.shutdown() } }
    DisposableEffect(state, beginModelTask, beginLiveGeneration) {
        state.beginModelTask = beginModelTask
        state.beginLiveGeneration = beginLiveGeneration
        onDispose {
            state.beginModelTask = null
            state.beginLiveGeneration = null
        }
    }
    if (state.startup == StartupState.Ready && databasePath != null) {
        if (notificationChatId != null) LaunchedEffect(state, notificationChatId) {
            state.chats.find { it.id == notificationChatId }?.let(state::requestOpen)
            onNotificationHandled()
        }
        LaunchedEffect(state) {
            withFrameNanos { }
            onReady()
        }
        val updates = state.updates
        if (state.panel != Panel.Welcome && updates.preferences.automatic) {
            val version = appVersionName()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            if (version != null) LaunchedEffect(lifecycle, updates, updates.preferences.prereleases) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    updates.monitor(version)
                }
            }
        }
    }
    val dark = state.appearance.isDark(isSystemInDarkTheme())
    val darkBars = remember(dark, state.styles) { StyleColors(state.styles, dark).ink == Color.White }
    LaunchedEffect(darkBars) { onDarkThemeChanged(darkBars) }
    val density = Density(
        density = system.density * (state.uiScalePercent / 100f),
        fontScale = if (state.followSystemFontScale) system.fontScale else 1f
    )
    // 按缩放前的窗口宽度选布局，避免调整应用缩放时跨档。
    val compact = LocalWindowInfo.current.containerSize.width < with(system) { 420.dp.roundToPx() }
    CompositionLocalProvider(LocalDensity provides density, LocalCompactLayout provides compact,
        LocalMarkdownImages provides state.markdownImages, LocalRenderCache provides state.renderCache,
        LocalLibraryImages providesComputed { images.value }, LocalStreamingAnimation provides state.streamingAnimation,
        LocalSmoothStreaming provides state.smoothStreaming, LocalStreamingFollow provides state.streamingFollow) {
        AppContent(state, dark, { failure ->
            StartupRecoveryScreen(failure, databasePath, createStore, state.viewModelScope, { generation++ },
                recoveryActions.takeIf { state.storageFailed })
        }, onStatusBarIconsChanged, onWelcomeClosed)
    }
}
