package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CardSheet(
    title: String, close: () -> Unit, action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = SheetInset, vertical = RowPadding)) {
            Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(title, Modifier.align(Alignment.Center), style = LocalTextStyle.current.merge(SheetTitleStyle))
                Box(Modifier.align(Alignment.CenterEnd)) { action() }
            }
            content()
        }
    }
}

private class SheetPage(val back: () -> Unit, val body: @Composable () -> Unit)
private val LocalPages = staticCompositionLocalOf<MutableList<SheetPage>?> { null }

@Composable
internal fun SheetDetail(
    title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    val pages = LocalPages.current ?: return CardSheet(title, back, content = content)
    val close by rememberUpdatedState(back)
    val body by rememberUpdatedState<@Composable () -> Unit> {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = PageInset, end = PageInset, bottom = PageInset)) {
            PanelTitle(title, close)
            content()
        }
    }
    DisposableEffect(pages) {
        val page = SheetPage({ close() }) { body() }
        pages.add(page)
        onDispose { pages.remove(page) }
    }
}

internal val inSheetPages: Boolean
    @Composable get() = LocalPages.current != null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SheetPopup(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(close, sheet, dismissOnBack = false) {
        SheetPages(close) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = PageInset).padding(bottom = PageInset)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = PanelTitleStyle)
                    IconButton(close) { Glyph(AppIcons.Close, "关闭$title", IconSizes.Medium) }
                }
                content()
            }
        }
    }
}

@Composable
internal fun SheetPages(close: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val pages = remember { mutableStateListOf<SheetPage>() }
    val current = pages.lastOrNull()
    val transition = updateTransition(current)
    val focus = LocalFocusManager.current
    DisposableEffect(current) { onDispose { focus.clearFocus() } }
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = current != null || close != null) {
        (current?.back ?: close)?.invoke()
    }
    val scale = LocalMotionScale.current
    CompositionLocalProvider(LocalPages provides pages) {
        Box(Modifier.fillMaxWidth().animateContentSize(motionTween(TransitionMillis))) {
            // 保留上级页面的编辑和滚动状态，过渡结束后不再测量或放置它。
            val outgoing = transition.currentState
            val layers = listOf(null) + pages + listOfNotNull(outgoing?.takeIf { it !in pages })
            for (page in layers) key(page) {
                val selected = page == current
                val opacity by transition.animateFloat(transitionSpec = {
                    if (targetState == page) tween(FeedbackMillis * scale, (TransitionMillis - FeedbackMillis) * scale)
                    else tween(PressMillis * scale)
                }) { if (it == page) 1f else 0f }
                val layer = if (selected) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                    .layout { measurable, constraints ->
                        val child = if (page == outgoing) measurable.measure(constraints) else null
                        layout(constraints.maxWidth, 0) { child?.place(0, 0) }
                    }
                Box(layer.graphicsLayer {
                    alpha = opacity
                    if (selected) {
                        scaleX = .985f + .015f * opacity
                        scaleY = scaleX
                    }
                }) {
                    if (page == null) content() else page.body()
                }
            }
        }
    }
}
