package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.SheetHandle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSheetExpansion(sheet: SheetState): SheetExpansion {
    val maxGap = LocalWindowInfo.current.containerSize.height * 0.1f
    return remember(sheet, maxGap) { SheetExpansion(maxGap) }
}

internal val HandleHeight = 39.dp

@Composable
internal fun ChatSheetHandle(expansion: SheetExpansion?, fraction: Float = 1f) {
    val handle = if (expansion != null) Modifier.nestedScroll(expansion).verticalScroll(rememberScrollState())
        else Modifier
    Box(handle.height(HandleHeight * fraction).wrapContentHeight().size(46.dp, 5.dp)
        .alpha(fraction).background(SheetHandle, CircleShape))
}

internal class SheetExpansion(private val maxGap: Float) : NestedScrollConnection {
    var gap by mutableFloatStateOf(maxGap)
        private set

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun contentHeight(fullProgress: Float = 0f) = with(LocalDensity.current) {
        val bottom = BottomSheetDefaults.modalWindowInsets.asPaddingValues().calculateBottomPadding()
        LocalWindowInfo.current.containerSize.height.toDp() - (gap.toDp() + HandleHeight) * (1f - fullProgress) - bottom
    }

    private fun drag(delta: Float): Offset {
        val previous = gap
        gap = (previous + delta).coerceIn(0f, maxGap)
        return Offset(0f, gap - previous)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0) drag(available.y) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0) drag(available.y) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (gap == 0f || gap == maxGap) return Velocity.Zero
        val projected = gap + available.y * 0.12f
        val target = if (projected < maxGap / 2) 0f else maxGap
        animate(gap, target, initialVelocity = available.y, animationSpec = spring(stiffness = 400f)) { value, _ ->
            gap = value.coerceIn(0f, maxGap)
        }
        return Velocity(0f, available.y)
    }
}
