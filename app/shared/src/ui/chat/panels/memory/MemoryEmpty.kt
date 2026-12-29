package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun ColumnScope.MemoryEmpty(title: String, stage: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.weight(1f).fillMaxWidth().padding(top = GroupSpacing, bottom = GroupSpacing + TouchTarget),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        MemoryIllustration(stage)
        Text(title, Modifier.padding(top = Spacing.Lg.size, bottom = Spacing.Sm.size), style = PanelTitleStyle)
        content()
    }
}

@Composable
private fun MemoryIllustration(stage: Boolean) {
    val ink = Ink
    val muted = Muted
    val paper = PanelSurface
    val back = Quiet
    val badge = remember(stage) {
        val path = if (stage) "M43 12v14l5 -3 4 4V13Z" else "M53 39q1 11 11 12 -10 1 -11 12 -1 -11 -11 -12 10 -1 11 -12Z"
        PathParser().parsePathString(path).toPath()
    }
    Canvas(Modifier.size(66.dp)) {
        scale(size.width / 68f, Offset.Zero) {
            val stroke = Stroke(1.6f, join = StrokeJoin.Round)
            rotate(-12f, Offset(31f, 34f)) {
                drawRoundRect(back, Offset(12f, 11f), Size(37f, 47f), CornerRadius(6f))
                drawRoundRect(muted, Offset(12f, 11f), Size(37f, 47f), CornerRadius(6f), style = stroke)
            }
            rotate(6f, Offset(38f, 34f)) {
                drawRoundRect(paper, Offset(20f, 10f), Size(36f, 48f), CornerRadius(6f))
                drawRoundRect(ink, Offset(20f, 10f), Size(36f, 48f), CornerRadius(6f), style = stroke)
                for (y in listOf(25f, 33f, 41f)) {
                    drawLine(muted, Offset(28f, y), Offset(if (y == 41f) 38f else 46f, y), 1.6f, StrokeCap.Round)
                }
            }
            drawPath(badge, ink)
            drawPath(badge, ink, style = stroke)
        }
    }
}
