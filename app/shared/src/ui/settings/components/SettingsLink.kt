package io.github.kineks0_0.luminaweave.ui.settings.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource

@Composable
internal fun SettingsLink(
    name: String, value: String = "", icon: DrawableResource? = null,
    trailing: @Composable (() -> Unit)? = null, click: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = ItemHeight).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Glyph(icon, tint = Color.Unspecified)
            Spacer(Modifier.width(IconGap))
        }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.padding(end = 8.dp), style = RowTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (value.isNotEmpty()) Text(value, Modifier.widthIn(max = with(LocalDensity.current) { 164.sp.toDp() })
                .padding(end = 4.dp), color = Muted, fontSize = ValueTextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
        Box(Modifier.size(IconSize), contentAlignment = Alignment.Center) { Glyph(AppIcons.ChevronRight, size = IconSizes.Medium) }
    }
}
