package io.github.kineks0_0.luminaweave.ui.settings.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }.padding(top = 14.dp, bottom = 6.dp),
        style = SectionTextStyle, fontWeight = Title)
}

@Composable
internal fun SettingsSection(title: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = SectionTextStyle)
        action()
    }
}

@Composable
internal fun GroupDivider() {
    HorizontalDivider(Modifier.padding(vertical = GroupSpacing / 2))
}
