package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import io.github.kineks0_0.luminaweave.app.plugins.Inventory
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun InventoryContent(inventory: Inventory?) {
    if (inventory?.paused == true) Text("长期记忆提取已暂停", style = NoteTextStyle)
    if (inventory == null || inventory.items.isEmpty()) {
        Text("背包是空的", Modifier.fillMaxWidth().padding(vertical = Spacing.Xl.size),
            style = SectionTextStyle, textAlign = TextAlign.Center)
        return
    }
    for ((index, item) in inventory.items.withIndex()) {
        if (index > 0) HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(vertical = RowPadding), verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                Text(item.name, Modifier.weight(1f), style = RowTextStyle, fontWeight = Title)
                item.quantity?.let { Text("× $it", style = RowTextStyle) }
            }
            if (item.description.isNotBlank()) Text(item.description, style = SectionTextStyle)
        }
    }
}
