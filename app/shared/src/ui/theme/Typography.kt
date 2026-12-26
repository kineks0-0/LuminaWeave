package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

internal object TypeScale {
    val Display = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold)
    val Heading = TextStyle(fontSize = 20.sp, fontWeight = Title)
    val Large = TextStyle(fontSize = 18.sp, lineHeight = 27.sp)
    val Body = TextStyle(fontSize = 17.sp, lineHeight = 24.sp)
    val Compact = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
    val Label = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val Caption = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
}

internal val PageTitleStyle = TypeScale.Display
internal val DetailTitleStyle = TypeScale.Heading
internal val RowTextStyle = TypeScale.Body
internal val SectionTextStyle @Composable get() = TypeScale.Label.copy(color = Muted)
internal val NoteTextStyle @Composable get() = TypeScale.Caption.copy(color = Muted)

internal val RoleNameStyle = TypeScale.Heading.copy(fontSize = 24.sp)
internal val RoleNameHintSize = 22.sp
internal val GreetingStyle = TypeScale.Heading.copy(fontSize = 24.sp)
internal val WelcomeTitleStyle = TypeScale.Heading.copy(fontSize = 22.sp)
internal val EntryTitleStyle = TypeScale.Heading.copy(fontSize = 22.sp)
internal val FeatureTitleStyle = TypeScale.Heading
internal val PanelTitleStyle = TypeScale.Heading
internal val OverviewTitleStyle = TypeScale.Heading
internal val SheetTitleStyle = TypeScale.Heading
internal val SubheadingStyle = TypeScale.Heading.copy(fontSize = 18.sp)

internal val UserMessageStyle = TypeScale.Large
internal val ReplyMessageStyle = TypeScale.Large.copy(lineHeight = 30.sp)
internal val ComposerTextStyle @Composable get() = TypeScale.Large.copy(lineHeight = 25.sp, color = ComposerInk)
internal val EditorTextStyle @Composable get() = TypeScale.Large.copy(lineHeight = 28.sp, color = Ink)
internal val ReadingTextStyle = TypeScale.Body.copy(lineHeight = 26.sp)
internal val PreviewTextStyle = TypeScale.Body.copy(lineHeight = 25.sp)
internal val SummaryTextStyle = TypeScale.Compact
internal val ExcerptTextStyle = TypeScale.Compact.copy(lineHeight = 23.sp)
internal val SearchTextStyle = TypeScale.Compact.copy(lineHeight = 20.sp)
internal val ValueTextSize = TypeScale.Compact.fontSize
internal val HintTextSize = 13.sp
internal val EntryRuleStyle = TypeScale.Caption.copy(fontSize = HintTextSize, lineHeight = 23.sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
