package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.settings.LauncherIconSamples
import io.github.kineks0_0.luminaweave.ui.settings.components.SampleGrid
import io.github.kineks0_0.luminaweave.ui.settings.components.SampleGroup
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource

private val sizes = listOf(IconSizes.Small, IconSizes.Compact, IconSizes.Medium, IconSizes.Default, IconSizes.Large)

@Composable
internal fun IconSamples() {
    var size by rememberSaveable { mutableIntStateOf(IconSizes.Default) }
    SampleGroup("图标尺寸", "dp") {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (value in sizes) {
                val selected = value == size
                Column(Modifier.weight(1f).clip(RoundedCornerShape(PreviewRadius))
                    .background(if (selected) Quiet else Color.Transparent)
                    .selectable(selected, role = Role.RadioButton) { size = value }.padding(vertical = Spacing.Xs.size),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(Spacing.Section.size), contentAlignment = Alignment.Center) {
                        Glyph(AppIcons.Book, size = value)
                    }
                    Text(value.toString(), style = NoteTextStyle, color = if (selected) Ink else Muted)
                }
            }
        }
    }
    IconGroup("界面图标", AppIcons.interfaceIcons, size, 72.sp)
    IconGroup("品牌标志", AppIcons.brands, size, 92.sp)
    LauncherIconSamples()
}

@Composable
private fun IconGroup(title: String, icons: List<Pair<String, DrawableResource>>, size: Int, columnWidth: TextUnit) {
    SampleGroup(title, "${icons.size} 个") {
        SampleGrid(icons, columnWidth) { (label, asset) ->
            Box(Modifier.size(Spacing.Section.size), contentAlignment = Alignment.Center) {
                Glyph(asset, size = size, tint = Color.Unspecified)
            }
            Text(label, style = NoteTextStyle, textAlign = TextAlign.Center)
        }
    }
}
