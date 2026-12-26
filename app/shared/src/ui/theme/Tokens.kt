package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class Spacing(val size: Dp) {
    Xxs(2.dp), Xs(4.dp), Sm(8.dp), Md(12.dp), Lg(16.dp), Xl(20.dp), Xxl(24.dp), Xxxl(32.dp), Section(40.dp)
}

internal object Radius {
    val Xs = 10.dp
    val Sm = 14.dp
    val Md = 16.dp
    val Lg = 18.dp
    val Xl = 20.dp
    val Xxl = 32.dp
}

internal object IconSizes {
    const val Small = 16
    const val Compact = 18
    const val Medium = 20
    const val Default = 24
    const val Large = 28
}

internal object StrokeWidth {
    val Fine = .6.dp
    val Thin = 1.dp
    val Strong = 2.dp
}

internal object Opacity {
    const val DisabledIcon = .20f
    const val Scrim = .34f
    const val DisabledTab = .55f
}

internal object Palette {
    val WarningDark = Color(0xff905416)
    val WarningLight = Color(0xffdbb18e)
    val HighlightDark = Color(0xff624372)
    val HighlightLight = Color(0xffefdef7)
    val White = Color.White
    val Gray50 = Color(0xfff5f5f6)
    val Gray100 = Color(0xffefeff1)
    val Gray300 = Color(0xffbbbbbe)
    val Gray400 = Color(0xffa0a0a0)
    val Gray500 = Color(0xff808085)
    val Gray600 = Color(0xff67676b)
    val Gray700 = Color(0xff454549)
    val Gray950 = Color(0xff101010)
    val Blue500 = Color(0xff0ba5eb)
    val Teal50 = Color(0xffe4eeed)
    val Teal500 = Color(0xff508d86)
    val Teal700 = Color(0xff376b66)
    val SourceWorldBook = Color(0xff238362)
    val SourceHistory = Color(0xff3975ca)
    val SourceCharacter = Color(0xff8255bd)
    val SourcePersona = Color(0xffb34e7c)
    val SourceExample = Color(0xff168298)
    val SourceInput = Color(0xffcb5b32)
    val SourceCompression = Color(0xffb77a16)
    val SourceSnippet = Color(0xff596780)
    val SourceScenario = Color(0xff998137)
    val SourceFormat = Color(0xff5e65ab)
    val SourceOther = Color(0xff545963)
}
