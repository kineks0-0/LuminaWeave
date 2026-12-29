package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import io.github.kineks0_0.luminaweave.app.plugins.memory.Inventory
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun InventoryContent(chat: Conversation, inventory: Inventory?, close: () -> Unit) {
    if (inventory?.paused == true) Text("长期记忆提取已暂停", style = NoteTextStyle)
    if (inventory == null || inventory.items.isEmpty()) {
        Text("背包是空的", Modifier.fillMaxWidth().padding(vertical = Spacing.Xl.size),
            style = SectionTextStyle, textAlign = TextAlign.Center)
        return
    }
    val canChoose = !chat.inHistory && !chat.busy
    for ((index, item) in inventory.items.withIndex()) {
        if (index > 0) HorizontalDivider()
        val choose = if (!canChoose) Modifier else Modifier.clickable(role = Role.Button) {
            chat.fillDraft("我拿出${item.name}")
            close()
        }
        Row(Modifier.fillMaxWidth().then(choose).heightIn(min = TouchTarget).padding(vertical = RowPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    Text(item.name, Modifier.weight(1f, fill = false), style = RowTextStyle, fontWeight = Title)
                    item.quantity?.let { Text("× $it", style = RowTextStyle) }
                }
                if (item.description.isNotBlank()) Text(item.description, style = SectionTextStyle)
            }
            if (canChoose) Text("填入草稿", style = TypeScale.Label)
        }
    }
}
