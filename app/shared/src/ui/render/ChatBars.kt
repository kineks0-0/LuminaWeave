package io.github.kineks0_0.luminaweave.ui.render

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.HintStyle

internal class BarSource(val layer: GraphicsLayer, val blurred: GraphicsLayer?) {
    var origin by mutableStateOf(Offset.Zero)

    fun capture(offscreen: Boolean = false) = Modifier.onGloballyPositioned { origin = it.positionInRoot() }.drawWithContent {
        layer.compositingStrategy = if (offscreen) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        layer.record { this@drawWithContent.drawContent() }
        // 提示共用壁纸的模糊层，不采集聊天列表或内嵌网页。
        blurred?.let {
            val radius = 9.dp.toPx()
            it.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            it.record { drawLayer(layer) }
        }
        drawLayer(layer)
    }
}

internal data class ChatBarColors(
    val top: Color, val bottom: Color, val topBlur: Float, val bottomBlur: Float,
    val wallpaper: BarSource? = null, val hintStyle: HintStyle? = null
)

internal val LocalChatBars = compositionLocalOf<ChatBarColors?> { null }
