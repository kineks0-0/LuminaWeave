package io.github.kineks0_0.luminaweave.ui.settings.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun SampleGroup(title: String, caption: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = GridGap)
        .border(StrokeWidth.Thin, Soft, RoundedCornerShape(PanelRadius)).padding(Spacing.Lg.size)) {
        FlowRow(Modifier.fillMaxWidth().padding(bottom = RowPadding), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.padding(end = Spacing.Sm.size), style = SubheadingStyle)
            if (caption.isNotEmpty()) Text(caption, style = NoteTextStyle)
        }
        content()
    }
}

@Composable
internal fun <T> SampleGrid(items: List<T>, columnWidth: TextUnit = 92.sp, cell: @Composable ColumnScope.(T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / with(LocalDensity.current) { columnWidth.toDp() }).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Lg.size)) {
            for (row in items.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    for (item in row) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { cell(item) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
