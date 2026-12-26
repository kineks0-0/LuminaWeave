package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalMotionScale = staticCompositionLocalOf { 1 }

@Composable
internal fun <T> motionTween(duration: Int) = tween<T>(duration * LocalMotionScale.current, easing = MotionEasing)

@Composable
internal fun <T> FadeThrough(target: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    updateTransition(target).FadeThrough(modifier, content = content)
}

@Composable
internal fun <T> Transition<T>.FadeThrough(
    modifier: Modifier, sizeTransform: SizeTransform? = null,
    content: @Composable (T) -> Unit
) {
    val scale = LocalMotionScale.current
    AnimatedContent(modifier, transitionSpec = {
        val delay = (TransitionMillis - FeedbackMillis) * scale
        val enter = fadeIn(tween(FeedbackMillis * scale, delay)) + scaleIn(tween(FeedbackMillis * scale, delay), initialScale = .985f)
        (enter togetherWith fadeOut(tween(PressMillis * scale))).using(sizeTransform)
    }) { content(it) }
}

@Composable
internal fun Transition<Tab>.TabPages(
    modifier: Modifier, fromDrawer: Boolean = false, retainChat: Boolean = true, retainLists: Boolean = true,
    content: @Composable (Tab) -> Unit
) {
    val scale = LocalMotionScale.current
    Box(modifier) {
        for (tab in Tab.entries) key(tab) {
            val selected = targetState == tab
            val opacity by animateFloat(transitionSpec = {
                when {
                    // 两页同步交叉淡化，避免旧页消失后短暂露出纯色背景。
                    !fromDrawer -> tween(FeedbackMillis * scale)
                    targetState == tab -> tween(360 * scale, easing = LinearOutSlowInEasing)
                    else -> tween(200 * scale)
                }
            }) { if (it == tab) 1f else 0f }
            val visible by remember { derivedStateOf { opacity > 0f } }
            val retain = when (tab) {
                Tab.Chat -> retainChat
                Tab.Library, Tab.Sessions -> retainLists
                Tab.Settings -> false
            }
            var visited by remember(retain) { mutableStateOf(selected) }
            if (selected && retain && !visited) SideEffect { visited = true }
            val page = when {
                selected || visible -> Modifier.zIndex(if (selected) 1f else 0f).graphicsLayer {
                    alpha = opacity
                    if (selected && !fromDrawer) {
                        scaleX = .985f + .015f * opacity
                        scaleY = scaleX
                    }
                }
                // 仅保留已访问的聊天和列表，离屏后不测量、不放置子树。
                retain && visited -> Modifier.clearAndSetSemantics { hideFromAccessibility() }
                    .layout { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
                else -> null
            }
            if (page != null) Box(Modifier.fillMaxSize().then(page)) { content(tab) }
        }
    }
}

@Composable
internal fun Modifier.selectionPill(
    selected: Int, slots: Float, color: Color, maxSize: DpSize? = null, pager: TabPagerState? = null
): Modifier {
    val position by pager?.position ?: animateFloatAsState(selected.toFloat(), motionTween(TransitionMillis))
    return drawBehind {
        val slotWidth = size.width / slots
        val pill = if (maxSize == null) Size(slotWidth, size.height) else
            Size(minOf(slotWidth, maxSize.width.toPx()), minOf(size.height, maxSize.height.toPx()))
        val left = if (layoutDirection == LayoutDirection.Ltr) position else slots - position - 1
        val offset = Offset(left * slotWidth + (slotWidth - pill.width) / 2, (size.height - pill.height) / 2)
        drawRoundRect(color, offset, pill, CornerRadius(pill.height / 2))
    }
}

@Composable
internal fun Modifier.pressFeedback(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val duration = if (pressed) PressMillis else FeedbackMillis
    val scale by animateFloatAsState(if (pressed) .96f else 1f, motionTween(duration))
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
internal fun DisclosureArrow(expanded: Boolean, size: Int = IconSizes.Compact, vertical: Boolean = false) {
    val angle by animateFloatAsState(if (!expanded) 0f else if (vertical) 180f else 90f, motionTween(FeedbackMillis))
    Box(Modifier.graphicsLayer { rotationZ = angle }) {
        if (vertical) Glyph(AppIcons.ChevronDown, size = size, tint = Muted)
        else Glyph(AppIcons.ChevronRight, size = size)
    }
}

// 按展开动画每帧的实际高度补足可见空间，最多移动到标题贴顶。
internal suspend fun LazyListState.revealExpansion(
    key: Any, motion: AnimationSpec<Float>, headerHeight: Int = 0, collapseBy: (Float) -> Float = { 0f }
) {
    fun row() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    val initial = row() ?: return
    if (initial.offset < 0) return animateScrollToItem(initial.index)
    val start = initial.offset + headerHeight
    scroll {
        var cover = headerHeight.toFloat()
        withFrameNanos { }
        animate(0f, 1f, animationSpec = motion) { progress, _ ->
            val item = row() ?: return@animate
            val top = item.offset + cover
            val overflow = item.offset + item.size - layoutInfo.viewportEndOffset
            val distance = minOf(overflow.toFloat(), top - start * (1f - progress))
            if (distance > 0f) {
                val hidden = collapseBy(distance)
                cover -= hidden
                scrollBy(distance - hidden)
            }
        }
    }
}

@Composable
internal fun Expandable(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(visible,
        enter = expandVertically(motionTween(TransitionMillis), expandFrom = Alignment.Top) + fadeIn(motionTween(FeedbackMillis)),
        exit = shrinkVertically(motionTween(TransitionMillis), shrinkTowards = Alignment.Top) + fadeOut(motionTween(FeedbackMillis))) {
        Column(modifier, content = content)
    }
}
