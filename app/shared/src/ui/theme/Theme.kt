package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

internal val LocalDarkTheme = staticCompositionLocalOf { false }
internal val Ink @Composable get() = MaterialTheme.colorScheme.onSurface
internal val Muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Soft @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest
internal val Quiet @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
internal val PageSurface @Composable get() = MaterialTheme.colorScheme.surface
internal val PanelSurface @Composable get() = LocalStyles.current.panel
internal val OnInk @Composable get() = LocalStyles.current.button.foreground()
internal val WarningInk @Composable get() = when {
    Palette.WarningDark.contrast(PageSurface) >= 4.5f -> Palette.WarningDark
    Palette.WarningLight.contrast(PageSurface) >= 4.5f -> Palette.WarningLight
    else -> Ink
}
internal val SearchHighlight @Composable get() = when {
    LocalStyles.current.selected -> SelectionColor
    Ink == Color.White -> Palette.HighlightDark
    else -> Palette.HighlightLight
}
internal val OnSearchHighlight @Composable get() = SearchHighlight.foreground()
internal val AdditionInk @Composable get() = when {
    Palette.Teal700.contrast(PageSurface) >= 4.5f -> Palette.Teal700
    Palette.Teal500.contrast(PageSurface) >= 4.5f -> Palette.Teal500
    Palette.Teal50.contrast(PageSurface) >= 4.5f -> Palette.Teal50
    else -> Ink
}
internal val RemovalInk @Composable get() = MaterialTheme.colorScheme.error.takeIf {
    it.contrast(PageSurface) >= 4.5f
} ?: Ink
internal val SecondaryInk @Composable get() = if (Ink == Color.White) Color(0xffcecece) else Palette.Gray700
internal val InactiveBranch = Palette.Gray500
internal val SheetHandle @Composable get() = if (LocalDarkTheme.current) Palette.Gray600 else Palette.Gray300
internal val SliderFill @Composable get() = if (LocalStyles.current.settings.seed == 0) Palette.Blue500 else MaterialTheme.colorScheme.primary
internal val CoverBackground @Composable get() = if (LocalDarkTheme.current) Color(0xff17312e) else Palette.Teal50
internal val CoverInitial @Composable get() = if (LocalDarkTheme.current) Color(0xff9dd7cf) else Palette.Teal700
internal val AssistantBackground = Palette.Teal500
internal val OverlayScrim = Color.Black.copy(alpha = Opacity.Scrim)
internal val ComposerSurface @Composable get() = LocalStyles.current.composer
internal val ComposerOutline @Composable get() = if (LocalDarkTheme.current) Color(0xff4f4f4f) else Color(0xffeaeaea)
internal val ComposerHint @Composable get() = if (LocalDarkTheme.current) Color(0xffafafaf) else Color(0xff8f8f8f)
internal val DisabledSendBackground @Composable get() = if (LocalDarkTheme.current) Palette.Gray700 else Soft
internal val ComposerAmbientShadow = Color(0x18000000)
internal val ComposerSpotShadow = Color(0x16000000)
internal val Title = FontWeight.SemiBold

private fun luminaColors(style: StyleColors, onPanel: Boolean) = with(style) {
    val surface = if (onPanel) panel else page
    val foreground = surface.foreground()
    val dark = foreground == Color.White
    val muted = if (surface == Color.Black) Color(0xffbcbcbc) else if (surface == Color(0xfffcfcfc) ||
        surface == Color.White) Palette.Gray600 else lerp(surface, foreground, .76f)
    val primary = if (button.contrast(surface) >= 4.5f) button else foreground
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val alternate = dark != night
    val control = if (alternate) lerp(surface, foreground, .12f) else soft
    base.copy(
        primary = primary, onPrimary = primary.foreground(), secondary = primary, onSecondary = primary.foreground(),
        secondaryContainer = if (selected) selection else foreground,
        onSecondaryContainer = if (selected) selection.foreground() else if (dark) Color.Black else Color.White,
        background = page, onBackground = ink, surface = surface, onSurface = foreground,
        surfaceContainerLowest = surface, surfaceContainerLow = panel, surfaceContainer = panel,
        surfaceContainerHigh = if (alternate) lerp(surface, foreground, .06f) else quiet,
        surfaceContainerHighest = control, surfaceVariant = control, onSurfaceVariant = muted, surfaceTint = Color.Transparent,
        outline = muted, outlineVariant = control, inverseSurface = foreground, inverseOnSurface = surface
    )
}

@Composable
internal fun LuminaTheme(dark: Boolean, settings: AppearanceSettings = AppearanceSettings(), content: @Composable () -> Unit) {
    val style = remember(dark, settings) { StyleColors(settings, dark) }
    LuminaTheme(style, content)
}

@Composable
internal fun LuminaTheme(style: StyleColors, content: @Composable () -> Unit) {
    val colors = remember(style) { luminaColors(style, false) }
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalDarkTheme provides style.night, LocalStyles provides style,
            LocalContentColor provides colors.onSurface, content = content)
    }
}

@Composable
internal fun PanelContent(content: @Composable () -> Unit) {
    val style = LocalStyles.current
    if (style.panel.foreground() == Ink) return content()
    val scheme = remember(style) { luminaColors(style, true) }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}
