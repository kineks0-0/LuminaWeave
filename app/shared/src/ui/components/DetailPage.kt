package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun <T : Any> DetailOverlay(
    page: T?, enterSpec: FiniteAnimationSpec<IntOffset> = tween(TransitionMillis), content: @Composable (T) -> Unit
) {
    // 空闲时跳过叠层布局，关闭时保留内容直到退场结束。
    val transition = updateTransition(page)
    if (page == null && transition.currentState == null && !transition.isRunning) return
    transition.AnimatedContent(contentKey = { it != null }, transitionSpec = {
        (slideInHorizontally(enterSpec) { it } togetherWith
            slideOutHorizontally(tween(TransitionMillis)) { it }).using(null)
    }) { current ->
        if (current != null) content(current)
    }
}

@Composable
internal fun DetailPage(
    title: String, back: () -> Unit, actions: @Composable () -> Unit = {},
    contentInset: Dp = PageInset,
    onTitleClick: (() -> Unit)? = null,
    titleInset: Dp = 64.dp,
    backLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) { back() }
    Surface(Modifier.fillMaxSize(), color = PageSurface) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize()) {
                Layout(modifier = Modifier.fillMaxWidth().heightIn(min = ToolbarHeight)
                    .padding(horizontal = PageInset - ActionInset), content = {
                    if (backLabel != null) TextButton(back) {
                        Text(backLabel)
                    } else IconButton(back) {
                        Glyph(AppIcons.ChevronLeft, "返回")
                    }
                    if (onTitleClick == null) {
                        Text(title, style = DetailTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Row(Modifier.clickable(role = Role.Button, onClick = onTitleClick).heightIn(min = TouchTarget),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f, fill = false), style = DetailTitleStyle,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph(AppIcons.ChevronDown, size = IconSizes.Medium)
                    }
                    Box { actions() }
                }) { (navigation, heading, buttons), constraints ->
                    val width = constraints.maxWidth
                    val loose = constraints.copy(minWidth = 0, minHeight = 0)
                    val nav = navigation.measure(loose)
                    val controls = buttons.measure(loose.copy(maxWidth = width - nav.width))
                    // 先给两端操作留出实际宽度，标题在剩余空间内尽量靠近页面中心。
                    val inset = titleInset.roundToPx()
                    val start = maxOf(inset, nav.width)
                    val end = width - maxOf(inset, controls.width)
                    val label = heading.measure(loose.copy(maxWidth = (end - start).coerceAtLeast(0)))
                    val height = maxOf(constraints.minHeight, nav.height, controls.height, label.height)
                    layout(width, height) {
                        nav.placeRelative(0, (height - nav.height) / 2)
                        val x = ((width - label.width) / 2).coerceIn(start, maxOf(start, end - label.width))
                        label.placeRelative(x, (height - label.height) / 2)
                        controls.placeRelative(width - controls.width, (height - controls.height) / 2)
                    }
                }
                Column(Modifier.fillMaxSize().padding(horizontal = contentInset), content = content)
            }
        }
    }
}
