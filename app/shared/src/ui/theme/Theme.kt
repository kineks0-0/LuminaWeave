package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

internal val LocalDarkTheme = staticCompositionLocalOf { false }
internal val Ink @Composable get() = MaterialTheme.colorScheme.onSurface
internal val Muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Soft @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest
internal val Quiet @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
internal val PageSurface @Composable get() = MaterialTheme.colorScheme.surface
internal val PanelSurface @Composable get() = MaterialTheme.colorScheme.surfaceContainer
internal val OnInk @Composable get() = MaterialTheme.colorScheme.onPrimary
internal val SecondaryInk @Composable get() = if (LocalDarkTheme.current) Color(0xffcecece) else Palette.Gray700
internal val InactiveBranch = Palette.Gray500
internal val SheetHandle @Composable get() = if (LocalDarkTheme.current) Palette.Gray600 else Palette.Gray300
internal val SliderFill = Palette.Blue500
internal val CoverBackground @Composable get() = if (LocalDarkTheme.current) Color(0xff17312e) else Palette.Teal50
internal val CoverInitial @Composable get() = if (LocalDarkTheme.current) Color(0xff9dd7cf) else Palette.Teal700
internal val AssistantBackground = Palette.Teal500
internal val OverlayScrim = Color.Black.copy(alpha = Opacity.Scrim)
internal val ComposerSurface @Composable get() = if (LocalDarkTheme.current) Color(0xff303030) else Palette.White
internal val ComposerOutline @Composable get() = if (LocalDarkTheme.current) Color(0xff4f4f4f) else Color(0xffeaeaea)
internal val ComposerHint @Composable get() = if (LocalDarkTheme.current) Color(0xffafafaf) else Color(0xff8f8f8f)
internal val DisabledSendBackground @Composable get() = if (LocalDarkTheme.current) Palette.Gray700 else Soft
internal val ComposerAmbientShadow = Color(0x18000000)
internal val ComposerSpotShadow = Color(0x16000000)
internal val Title = FontWeight.SemiBold

private fun luminaColors(dark: Boolean) = with(Palette) {
    val page = if (dark) Color.Black else Color(0xfffcfcfc)
    val panel = if (dark) Color(0xff171717) else White
    val ink = if (dark) White else Gray950
    val onInk = if (dark) Color.Black else White
    val muted = if (dark) Color(0xffbcbcbc) else Gray600
    val soft = if (dark) Color(0xff2c2c2c) else Gray100
    val quiet = if (dark) Color(0xff212121) else Gray50
    val base = if (dark) darkColorScheme() else lightColorScheme()
    base.copy(
        primary = ink, onPrimary = onInk, secondary = ink, onSecondary = onInk,
        secondaryContainer = ink, onSecondaryContainer = onInk,
        background = page, onBackground = ink, surface = page, onSurface = ink,
        surfaceContainerLowest = page, surfaceContainerLow = panel, surfaceContainer = panel,
        surfaceContainerHigh = quiet, surfaceContainerHighest = soft,
        surfaceVariant = soft, onSurfaceVariant = muted, surfaceTint = Color.Transparent,
        outline = muted, outlineVariant = soft, inverseSurface = ink, inverseOnSurface = onInk
    )
}

private val lightColors = luminaColors(false)
private val darkColors = luminaColors(true)

@Composable
internal fun LuminaTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) darkColors else lightColors
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalDarkTheme provides dark, LocalContentColor provides colors.onSurface, content = content)
    }
}
