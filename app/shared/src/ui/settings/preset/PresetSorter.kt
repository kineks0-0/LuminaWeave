package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt

@Composable
internal fun SortPage(settings: PromptSettings, module: PresetModule, cancel: () -> Unit, save: (PromptSettings) -> Unit) {
    var draft by remember { mutableStateOf(settings) }
    val order = draft.order(module)
    val indexes = order.indices.filter { order[it].type != BlockType.Format }
    DetailPage("调整顺序", cancel, {
        TextButton({ save(draft) }) { Text("完成") }
    }, backLabel = "取消") {
        Text("${module.label} · ${indexes.size} 项", Modifier.padding(bottom = RowPadding), style = NoteTextStyle)
        PresetSorter(indexes.map(order::get), module == PresetModule.Compression, settings.worldBooks) { from, to ->
            draft = draft.move(indexes[from], indexes[to], module)
        }
    }
}

@Composable
private fun PresetSorter(blocks: List<PromptBlock>, compressing: Boolean, worldBooks: Boolean, move: (Int, Int) -> Unit) {
    val scroll = rememberScrollState()
    val height = ItemHeight
    val row = with(LocalDensity.current) { height.roundToPx().toFloat() }
    var from by remember { mutableIntStateOf(-1) }
    var offset by remember { mutableFloatStateOf(0f) }
    val commit by rememberUpdatedState(move)
    val target by remember(row, blocks.size) {
        derivedStateOf { (from + (offset / row).roundToInt()).coerceIn(blocks.indices) }
    }
    LaunchedEffect(from) {
        if (from < 0) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val y = from * row + offset - scroll.value
            val speed = when {
                y < 0 -> -row / 8
                y + row > scroll.viewportSize -> row / 8
                else -> 0f
            }
            if (speed != 0f) offset += scroll.scrollBy(speed)
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
        blocks.forEachIndexed { index, block ->
            val label = block.label(compressing)
            val dragging = index == from
            Box(Modifier.fillMaxWidth().height(height).zIndex(if (dragging) 1f else 0f)
                .graphicsLayer {
                    translationY = when {
                        from < 0 -> 0f
                        dragging -> offset
                        index in (from + 1)..target -> -row
                        index in target until from -> row
                        else -> 0f
                    }
                }.background(if (dragging) Soft else PageSurface)) {
                HorizontalDivider()
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(TouchTarget).pointerInput(index, row) {
                        detectVerticalDragGestures(
                            onDragStart = { offset = 0f; from = index },
                            onDragCancel = { from = -1 },
                            onDragEnd = {
                                if (index != target) commit(index, target)
                                from = -1
                            }
                        ) { change, dy ->
                            change.consume()
                            offset = (offset + dy).coerceIn(-index * row, (blocks.lastIndex - index) * row)
                        }
                    }, contentAlignment = Alignment.Center) {
                        Glyph(AppIcons.Menu, "拖动$label", IconSizes.Default, Muted)
                    }
                    block.SourceMark(compressing, worldBooks)
                    Text(label, Modifier.weight(1f), style = RowTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    for (step in listOf(-1, 1)) {
                        val enabled = index + step in blocks.indices && from < 0
                        IconButton({ move(index, index + step) }, enabled = enabled) {
                            Box(Modifier.rotate(if (step < 0) 180f else 0f)) {
                                Glyph(AppIcons.ChevronDown, (if (step < 0) "上移" else "下移") + label,
                                    IconSizes.Medium, if (enabled) Ink else Ink.copy(alpha = Opacity.DisabledIcon))
                            }
                        }
                    }
                }
            }
        }
    }
}
