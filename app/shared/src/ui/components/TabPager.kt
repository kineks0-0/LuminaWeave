package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import io.github.kineks0_0.luminaweave.ui.theme.MotionEasing
import io.github.kineks0_0.luminaweave.ui.theme.TransitionMillis
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun rememberTabPagerState(pageCount: Int, initialPage: Int = 0): TabPagerState {
    val pager = rememberPagerState(initialPage = initialPage) { pageCount }
    return remember(pager) { TabPagerState(pager) }
}

// 以一屏为单位记录页面的位置和可见范围，改点时从现有画面接续。
internal data class PageSlice(val x: Float, val left: Float = maxOf(x, 0f), val right: Float = minOf(x + 1f, 1f)) {
    fun moveBy(delta: Float) = PageSlice(x + delta, maxOf(left + delta, 0f), minOf(right + delta, 1f))
}

internal class TabSlide(
    val start: Float, val from: Int, val target: Int, visible: Map<Int, PageSlice>
) {
    val progress = Animatable(0f)
    private val incoming = visible[target] ?: PageSlice(if (target >= start) 1f else -1f)
    val pages = visible + (target to incoming)

    fun slice(index: Int): PageSlice {
        val page = pages.getValue(index)
        val t = progress.value
        if (index == target) return PageSlice(lerp(page.x, 0f, t), lerp(page.left, 0f, t), lerp(page.right, 1f, t))
        // 目标页向两侧展开，其余页面只移出当前露出的部分。
        val distance = if (page.left < incoming.left) -incoming.left else 1f - incoming.right
        return page.moveBy(distance * t)
    }
}

@Stable
internal class TabPagerState(val pager: PagerState) {
    var slide by mutableStateOf<TabSlide?>(null)
        private set
    private val selections = MutatorMutex()
    private val animation = tween<Float>(TransitionMillis, easing = MotionEasing)
    val scrolling by derivedStateOf { pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f }

    val currentPage by derivedStateOf {
        slide?.let { if (it.progress.value < .5f) it.from else it.target } ?: pager.currentPage
    }
    val settledPage get() = pager.settledPage
    val position = derivedStateOf {
        slide?.let { lerp(it.start, it.target.toFloat(), it.progress.value) }
            ?: (pager.currentPage + pager.currentPageOffsetFraction)
    }

    suspend fun selectTab(index: Int) {
        val previous = slide
        if (previous?.target == index) return
        val start = position.value
        val from = currentPage
        selections.mutate {
            if (previous == null && abs(index - from) <= 1) {
                pager.animateScrollToPage(index, animationSpec = animation)
                return@mutate
            }
            if (pager.isScrollInProgress) pager.stopScroll()
            val visible = previous?.let { it.pages.keys.associateWith(it::slice) }
                ?: pager.layoutInfo.visiblePagesInfo.associate { it.index to PageSlice(it.index - start) }
            val next = TabSlide(start, from, index, visible.filterValues { it.right > it.left })
            slide = next
            try {
                next.progress.animateTo(1f, animation)
                pager.requestScrollToPage(index)
            } finally {
                slide = null
            }
        }
    }
}

@Composable
internal fun TabPager(
    state: TabPagerState, modifier: Modifier, userScrollEnabled: Boolean = true,
    retainedPage: Int? = null, content: @Composable (Int) -> Unit
) {
    val pager = state.pager
    val slide = state.slide
    val enabled = userScrollEnabled && slide == null
    val paging = if (enabled) Modifier.mousePaging(pager) else Modifier
    val extra = slide?.pages?.keys?.maxOf { abs(it - pager.currentPage) } ?: 0
    HorizontalPager(pager, modifier.then(paging), userScrollEnabled = enabled, verticalAlignment = Alignment.Top,
        beyondViewportPageCount = extra, key = { it }) { index ->
        // 跨页时中间槽位只占位，落定帧也不组合它们的内容。
        val visible = if (slide != null) index in slide.pages else index == pager.currentPage || state.scrolling
        if (index == retainedPage) {
            val container = LocalPinnableContainer.current
            DisposableEffect(container) {
                val handle = container?.pin()
                onDispose { handle?.release() }
            }
        }
        if (visible || index == retainedPage) {
            // 保留已测量的列表，离屏时不放置，避免参与绘制和交互。
            val page = if (visible) Modifier.slidePage(slide, pager, index) else Modifier.layout { measurable, constraints ->
                val child = measurable.measure(constraints)
                layout(child.width, child.height) {}
            }
            Box(Modifier.fillMaxSize().then(page)) { content(index) }
        }
    }
}

private fun Modifier.slidePage(slide: TabSlide?, pager: PagerState, index: Int): Modifier {
    if (slide == null) return this
    return offset {
        val offset = slide.slice(index).x - pager.getOffsetDistanceInPages(index)
        IntOffset((offset * pager.layoutInfo.pageSize).roundToInt(), 0)
    }.drawWithContent {
        val page = slide.slice(index)
        val left = (page.left - page.x) * size.width
        val right = (page.right - page.x) * size.width
        val rtl = layoutDirection == LayoutDirection.Rtl
        clipRect(if (rtl) size.width - right else left, 0f, if (rtl) size.width - left else right, size.height) {
            this@drawWithContent.drawContent()
        }
    }
}
