package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import io.github.kineks0_0.luminaweave.ui.theme.PageInset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.roundToInt

internal class DetailHeader : NestedScrollConnection {
    private var height by mutableIntStateOf(0)
    private var hidden by mutableFloatStateOf(0f)
    val collapsed by derivedStateOf { height > 0 && hidden.roundToInt() >= height }

    suspend fun collapse(spec: AnimationSpec<Float>) {
        if (!collapsed) animate(hidden, height.toFloat(), animationSpec = spec) { value, _ -> hidden = value }
    }

    private fun move(delta: Float): Float {
        val previous = hidden
        hidden = (hidden - delta).coerceIn(0f, height.toFloat())
        return previous - hidden
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource) =
        Offset(0f, move(available.y.coerceAtMost(0f)))

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(0f, move(available.y.coerceAtLeast(0f)))

    @Composable
    fun Cover(content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.clipToBounds().scrollable(rememberScrollableState(::move), Orientation.Vertical)
            .layout { measurable, constraints ->
                val child = measurable.measure(constraints.copy(maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
                val shift = hidden.roundToInt().coerceAtMost(child.height)
                layout(child.width, (child.height - shift).coerceAtMost(constraints.maxHeight)) {
                    child.placeRelative(0, -shift)
                }
            }.onSizeChanged {
                if (collapsed) hidden = it.height.toFloat()
                height = it.height
            }.padding(horizontal = PageInset), content = content)
    }
}
