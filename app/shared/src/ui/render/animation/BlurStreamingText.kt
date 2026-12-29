package io.github.kineks0_0.luminaweave.ui.render.animation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect

private val MaxBlur = 10.dp
private val SlideOffset = 8.dp

internal data class BlurRun(val start: Int, val end: Int, val progress: Float, val focus: Float)

@Composable
internal fun BlurStreamingText(
    content: AnnotatedString, style: TextStyle, cursor: Map<String, InlineTextContent>,
    runs: List<BlurRun>, onTextLayout: (TextLayoutResult) -> Unit
) {
    // 末段换行或被解析后会缩短，旧图层的范围只能读取同一份文字的排版。
    var layout by remember(content) { mutableStateOf<TextLayoutResult?>(null) }
    Box {
        // 保留原排版、语义和内联光标，只从底层扣除仍在动画中的字形。
        BasicText(content, Modifier.drawWithContent {
            val result = layout
            if (result == null || runs.isEmpty()) drawContent()
            else clipPath(result.getPathForRange(runs.first().start, runs.last().end), ClipOp.Difference) {
                this@drawWithContent.drawContent()
            }
        }, style = style, inlineContent = cursor, onTextLayout = {
            layout = it
            onTextLayout(it)
        })

        for ((focus, group) in runs.groupBy { it.focus }) {
            if (focus == 0f) continue
            val start = group.first().start
            val end = group.last().end
            key(start) {
                val bounds by remember(content, start, end) {
                    derivedStateOf { layout?.getPathForRange(start, end)?.getBounds()?.roundToIntRect() }
                }
                val radius = MaxBlur * (1f - focus)
                Spacer(Modifier.matchParentSize().layout { measurable, constraints ->
                    val rect = bounds
                    val child = measurable.measure(Constraints.fixed(rect?.width ?: 0, rect?.height ?: 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        if (rect != null) child.place(rect.left, rect.top)
                    }
                }.blur(radius, BlurredEdgeTreatment.Unbounded)
                    .drawBehind {
                        val result = layout ?: return@drawBehind
                        val rect = bounds ?: return@drawBehind
                        for (run in group) {
                            val dy = SlideOffset.toPx() * (1f - run.progress)
                            translate(-rect.left.toFloat(), dy - rect.top) {
                                clipPath(result.getPathForRange(run.start, run.end)) {
                                    drawText(result, alpha = (run.progress / .72f).coerceAtMost(1f))
                                }
                            }
                        }
                    })
            }
        }
    }
}
