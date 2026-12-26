package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.HintStyle
import io.github.kineks0_0.luminaweave.ui.art.BarSource
import io.github.kineks0_0.luminaweave.ui.art.LocalChatBars
import io.github.kineks0_0.luminaweave.ui.theme.*

private val lightHints = lightColorScheme(primary = Palette.Gray950, onSurface = Palette.Gray950,
    onSurfaceVariant = Palette.Gray950)
private val darkHints = darkColorScheme(primary = Color.White, onSurface = Color.White,
    onSurfaceVariant = Color.White)

@Composable
internal fun HintRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    ChatHint { Row(modifier, verticalAlignment = Alignment.CenterVertically, content = content) }
}

@Composable
internal fun ChatHint(block: Boolean = false, enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) return content()
    val bars = LocalChatBars.current
    val style = bars?.hintStyle ?: return content()
    val light = style == HintStyle.Light
    val colors = if (light) lightHints else darkHints
    val modifier = if (style == HintStyle.Shadow) hintShadow() else {
        val tint = if (light) Color.White else Palette.Gray950
        Modifier.clip(RoundedCornerShape(Radius.Md))
            .hintGlass(bars.wallpaper, tint)
            .padding(horizontal = Spacing.Md.size, vertical = if (block) Spacing.Sm.size else Spacing.Xs.size)
    }
    Box(modifier) {
        MaterialTheme(colorScheme = colors) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
    }
}

@Composable
private fun Modifier.hintGlass(source: BarSource?, tint: Color): Modifier {
    val blurred = source?.blurred ?: return background(tint.copy(alpha = .82f))
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }.drawWithContent {
        val offset = source.origin - origin
        translate(offset.x, offset.y) { drawLayer(blurred) }
        drawRect(tint.copy(alpha = .68f))
        drawContent()
    }
}

@Composable
private fun hintShadow(): Modifier {
    val shadow = rememberGraphicsLayer()
    val radius = with(LocalDensity.current) { 1.5.dp.toPx() }
    val blur = remember(radius) { BlurEffect(radius, radius).takeIf { it.isSupported() } }
    val tint = remember { ColorFilter.tint(Color.Black) }
    return Modifier.drawWithContent {
        shadow.colorFilter = tint
        shadow.renderEffect = blur
        shadow.record { this@drawWithContent.drawContent() }
        translate(top = 1.dp.toPx()) { drawLayer(shadow) }
        drawContent()
    }
}
