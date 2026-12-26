package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun UnderlineTabs(
    labels: List<String>, pager: TabPagerState, modifier: Modifier = Modifier, edgePadding: Dp = 0.dp,
    fixed: Boolean = false, actions: (@Composable () -> Unit)? = null
) {
    val grouped = fixed && actions != null
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val bounds = remember { mutableStateMapOf<Int, Rect>() }
    val position by pager.position
    val thickness = 3.dp
    val underline = Ink
    val divider = MaterialTheme.colorScheme.outlineVariant
    val bar = modifier.fillMaxWidth()
    // 连续按 Tab 可能在一帧内穿过整组，焦点离开时重新对齐选中项。
    var focusExits by remember { mutableIntStateOf(0) }
    Row((if (fixed) bar else bar.horizontalScroll(scroll)).padding(horizontal = edgePadding)
        .onFocusChanged { if (!it.hasFocus) focusExits++ }.focusGroup()
        .selectableGroup().drawBehind {
        if (fixed) {
            val stroke = StrokeWidth.Thin.toPx()
            val y = size.height - stroke / 2
            drawLine(divider, Offset(0f, y), Offset(size.width, y), stroke)
        }
        val index = position.toInt()
        val current = bounds[index] ?: return@drawBehind
        val next = bounds[index + 1] ?: current
        val label = lerp(current, next, position - index)
        val height = thickness.toPx()
        val top = if (fixed) size.height - height else label.bottom + Spacing.Sm.size.toPx()
        drawRoundRect(underline, Offset(label.left, top),
            Size(label.width, height), CornerRadius(height / 2))
    }, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { index, label ->
            val selected = index == pager.currentPage
            val tab = if (grouped) Modifier else if (fixed) Modifier.weight(1f) else {
                val requester = remember { BringIntoViewRequester() }
                LaunchedEffect(selected, scroll.viewportSize, scroll.maxValue, focusExits) {
                    if (selected && scroll.viewportSize > 0 && scroll.maxValue > 0) {
                        withFrameNanos { }
                        when (index) {
                            0 -> scroll.animateScrollTo(0)
                            labels.lastIndex -> scroll.animateScrollTo(scroll.maxValue)
                            else -> requester.bringIntoView()
                        }
                    }
                }
                Modifier.bringIntoViewRequester(requester)
            }
            Text(label, tab
                .selectable(selected, role = Role.Tab) { scope.launch { pager.selectTab(index) } }
                .sizeIn(minWidth = TouchTarget, minHeight = TouchTarget)
                .wrapContentSize(if (grouped) Alignment.CenterStart else Alignment.Center)
                .padding(horizontal = Spacing.Xs.size).padding(bottom = if (fixed) 0.dp else Spacing.Sm.size + thickness)
                .onPlaced { bounds[index] = it.boundsInParent() },
                style = if (fixed) TypeScale.Label.copy(color = if (selected) Ink else Muted) else RowTextStyle,
                fontWeight = if (selected) Title else null, maxLines = 1)
        }
        if (grouped) Spacer(Modifier.weight(1f))
        actions?.invoke()
    }
}

// HorizontalPager 已处理触摸与触控板。鼠标按住列表项横拖时，越过拖动阈值才接管点击。
@Composable
internal fun Modifier.mousePaging(pager: PagerState): Modifier {
    val scope = rememberCoroutineScope()
    val fling = PagerDefaults.flingBehavior(pager)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    return pointerInput(pager, fling, direction) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, delta ->
                change.consume()
                pager.dispatchRawDelta(direction * delta)
            } ?: return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPosition(start.uptimeMillis, start.position)
            horizontalDrag(start.id) { change ->
                tracker.addPosition(change.uptimeMillis, change.position)
                pager.dispatchRawDelta(direction * change.positionChange().x)
                change.consume()
            }
            val velocity = direction * tracker.calculateVelocity().x
            scope.launch { pager.scroll { with(fling) { performFling(velocity) } } }
        }
    }
}
