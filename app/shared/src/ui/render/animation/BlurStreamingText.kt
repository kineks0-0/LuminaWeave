package io.github.kineks0_0.luminaweave.ui.render.animation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect

private val MaxBlur = 10.dp
private val SlideOffset = 8.dp

@Composable
internal fun BlurStreamingText(
    content: AnnotatedString, style: TextStyle, cursor: Map<String, InlineTextContent>,
    runs: List<FadeSegment>, onTextLayout: (TextLayoutResult) -> Unit, progress: (Long) -> Float
) {
    // 末段换行或被解析后会缩短，旧图层的范围只能读取同一份文字的排版。
    var layout by remember(content) { mutableStateOf<TextLayoutResult?>(null) }
    Box {
        // 保留原排版、语义和内联光标，只从底层扣除仍在动画中的字形。
        BasicText(content, Modifier.drawWithCache {
            val mask = if (runs.isEmpty()) null else layout?.getPathForRange(runs.first().start, runs.last().end)
            onDrawWithContent {
                if (mask == null) drawContent()
                else clipPath(mask, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
            }
        }, style = style, inlineContent = cursor, onTextLayout = {
            layout = it
            onTextLayout(it)
        })

        // 分组和字形范围只随内容变化，动画时钟只在图层和绘制阶段读取。
        for ((layerStart, group) in runs.groupBy { it.layerStart }) {
            if (layerStart < 0L) continue
            val start = group.first().start
            val end = group.last().end
            key(start) {
                val bounds by remember(content, start, end) {
                    derivedStateOf { layout?.getPathForRange(start, end)?.getBounds()?.roundToIntRect() }
                }
                Spacer(Modifier.matchParentSize().layout { measurable, constraints ->
                    val rect = bounds
                    val child = measurable.measure(Constraints.fixed(rect?.width ?: 0, rect?.height ?: 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        if (rect != null) child.place(rect.left, rect.top)
                    }
                }.graphicsLayer {
                    val radius = (MaxBlur * (1f - progress(layerStart))).toPx()
                    renderEffect = if (radius > 0f) {
                        BlurEffect(radius, radius, TileMode.Decal).takeIf { it.isSupported() }
                    } else null
                }.drawWithCache {
                    val result = layout
                    val rect = bounds
                    if (result == null || rect == null) return@drawWithCache onDrawBehind { }
                    val paths = group.map { result.getPathForRange(it.start, it.end) }
                    onDrawBehind {
                        for (index in group.indices) {
                            val t = progress(group[index].bornNanos)
                            if (t <= 0f) continue
                            val dy = SlideOffset.toPx() * (1f - t)
                            translate(-rect.left.toFloat(), dy - rect.top) {
                                clipPath(paths[index]) { drawText(result, alpha = (t / .72f).coerceAtMost(1f)) }
                            }
                        }
                    }
                })
            }
        }
    }
}
