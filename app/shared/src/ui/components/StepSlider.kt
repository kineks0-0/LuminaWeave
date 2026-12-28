package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt

@Composable
internal fun sliderState(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0): SliderState {
    val state = remember(steps, range) { SliderState(value, steps, range) }
    state.value = value
    return state
}

@Composable
internal fun StepSlider(
    label: String, options: List<String>, index: Int, modifier: Modifier = Modifier, enabled: Boolean = true, select: (Int) -> Unit
) {
    if (options.size < 2) return
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // 未指定档位时保持空轨道。初次点击第一档不会触发原生滑条的值变化。
    var unselected by remember(index) { mutableStateOf(index < 0) }
    Box(modifier.fillMaxWidth().height(TouchTarget)) {
        StepTrack(options.size, index, Modifier.fillMaxSize().padding(vertical = 2.dp), focused)
        Slider(
            state = sliderState(index.coerceAtLeast(0).toFloat(), 0f..options.lastIndex.toFloat(), options.size - 2),
            onValueChange = { value ->
                unselected = false
                val next = value.roundToInt()
                if (next != index) select(next)
            },
            onValueChangeFinished = { if (unselected) select(0) },
            interactionSource = source, enabled = enabled,
            modifier = Modifier.fillMaxSize().onPreviewKeyEvent {
                if (!enabled || it.type != KeyEventType.KeyDown || it.key != Key.DirectionLeft && it.key != Key.DirectionRight)
                    return@onPreviewKeyEvent false
                val delta = if ((it.key == Key.DirectionRight) != rtl) 1 else -1
                select((index + delta).coerceIn(options.indices))
                true
            }.semantics {
                contentDescription = label
                stateDescription = options.getOrNull(index) ?: "默认"
            },
            thumb = { Spacer(Modifier.size(44.dp)) },
            track = { Spacer(Modifier.fillMaxWidth()) }
        )
    }
}

@Composable
internal fun StepTrack(count: Int, index: Int, modifier: Modifier, focused: Boolean = false) {
    val track = Soft
    val fill = SliderFill
    val mark = SheetHandle
    Canvas(modifier) {
        val radius = size.height / 2
        val step = (size.width - size.height) / (count - 1)
        val x = radius + index * step
        val corners = CornerRadius(radius)
        scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
            drawRoundRect(track, cornerRadius = corners)
            if (index >= 0) drawRoundRect(fill, size = Size(x + radius, size.height), cornerRadius = corners)
            val interval = if (step < radius * .55f) 5 else 1
            for (i in 0 until count step interval) {
                val color = if (i < index) Palette.White.copy(alpha = .3f) else mark
                drawCircle(color, radius * .2f, Offset(radius + i * step, radius))
            }
            if (index >= 0) drawCircle(Palette.White, radius * .82f, Offset(x, radius))
            if (focused) drawCircle(fill, radius * .24f, Offset(x.coerceAtLeast(radius), radius))
        }
    }
}
