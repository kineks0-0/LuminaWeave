package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource

@Composable
internal fun PanelTitle(title: String, back: (() -> Unit)? = null) {
    PanelHeading(title, back, Modifier.padding(bottom = Spacing.Xl.size))
}

@Composable
internal fun PanelHeading(title: String, back: (() -> Unit)?, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (back != null) IconButton(back, Modifier.align(Alignment.CenterStart)) {
            Glyph(AppIcons.ChevronLeft, "返回")
        }
        Text(title, style = LocalTextStyle.current.merge(PanelTitleStyle))
    }
}

@Composable
internal fun PanelRow(icon: DrawableResource?, name: String, value: String = "",
                     selected: Boolean = false, showChevron: Boolean = true, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = ItemHeight).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        if (icon != null) Glyph(icon, tint = Color.Unspecified)
        Text(name, Modifier.weight(1f), style = RowTextStyle)
        if (value.isNotEmpty()) Text(value, Modifier.widthIn(max = 185.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = ValueTextSize)
        Crossfade(selected, animationSpec = tween(FeedbackMillis)) { checked ->
            when {
                checked -> Glyph(AppIcons.Check, size = IconSizes.Medium)
                showChevron -> Glyph(AppIcons.ChevronRight, size = IconSizes.Medium)
                else -> Spacer(Modifier.size(IconSizes.Medium.dp))
            }
        }
    }
}
