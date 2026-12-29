package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

internal val LocalCompactLayout = staticCompositionLocalOf { false }
internal val PageInset @Composable get() = if (LocalCompactLayout.current) Spacing.Xl.size else Spacing.Xxl.size
internal val ListPortraitSize = 54.dp
internal val GroupSpacing = Spacing.Xxl.size
internal val ItemHeight = 52.dp
internal val NestedInset = Spacing.Xl.size
internal val IconGap = Spacing.Md.size
internal val ContentMaxWidth = 780.dp
internal val ToolbarHeight = 64.dp
internal val TouchTarget = 48.dp
internal val PopupMenuMinWidth = 160.dp
internal val NavigationPillSize = DpSize(64.dp, 40.dp)
internal val IconSize = IconSizes.Default.dp
internal val ActionHeight = 56.dp
internal val GridGap = Spacing.Md.size
internal val RowPadding = Spacing.Md.size
internal val ListContentPadding @Composable get() = PaddingValues(horizontal = PageInset - IconGap, vertical = RowPadding)
internal val SheetInset = 22.dp
internal val ChatInset = Spacing.Xl.size
internal val TranscriptInset = 19.dp
internal val MessageSpacing = 27.dp
internal val BubbleHorizontalPadding = 17.dp
internal val BubbleVerticalPadding = 11.dp
// 48 dp 按钮包住 24 dp 图标，按钮的外侧留白可伸入页面边距。
internal val ActionInset = (TouchTarget - IconSize) / 2

internal val GridCardRadius = 15.dp
internal val RoleCoverRadius = Radius.Xl
internal val MessageBubbleRadius = 25.dp
internal val ComposerRadius = Radius.Xxl
internal const val CompactSwitchScale = .70f
internal val CompactSendSize = 34.dp

internal fun composerPadding(compact: Boolean, showOptions: Boolean) =
    if (compact) PaddingValues(start = if (showOptions) 5.dp else 8.dp)
    else PaddingValues(horizontal = 8.dp, vertical = 6.dp)

internal fun composerTextStart(compact: Boolean, showOptions: Boolean) =
    if (compact && showOptions) 3.dp else 8.dp

internal val CompactCardRadius = Radius.Sm
internal val PanelRadius = Radius.Md
internal val PopupMenuRadius = Radius.Lg
internal val CoverRadius = Radius.Lg
internal val SessionRadius = Radius.Xl
internal val EditorRadius = Radius.Xl
internal val BranchRadius = Radius.Lg
internal val PreviewRadius = Radius.Xs
internal val StopRadius = 3.dp

internal const val PressMillis = 90
internal const val FeedbackMillis = 150
internal const val TransitionMillis = 220
internal const val ReplyFocusMillis = 450
internal const val ReplyDefocusMillis = 280
internal const val BlurRevealMillis = 500
internal const val HeightTransitionMillis = 550
internal val MotionEasing = FastOutSlowInEasing

internal val ComposerElevation = 7.dp
internal val PopupMenuElevation = 8.dp
internal val ComposerBorder = StrokeWidth.Fine
