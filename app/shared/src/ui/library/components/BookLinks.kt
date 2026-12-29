package io.github.kineks0_0.luminaweave.ui.library.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.CheckRow
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun LinkedBooks(library: LibraryData, linked: List<String>, change: (List<String>) -> Unit) {
    var showLinks by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { showLinks = true }.padding(vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(AppIcons.Book, size = 20)
        Text("关联世界书", Modifier.padding(start = IconGap), fontWeight = Title)
        Text(linked.mapNotNull { library.name(it) }.joinToString("、"),
            Modifier.weight(1f).padding(horizontal = 10.dp), color = Muted)
        Glyph(AppIcons.Plus, size = 20)
    }
    if (showLinks) BookLinkSheet("关联世界书", library, linked, { showLinks = false }, change)
}

@Composable
internal fun BookLinkSheet(
    title: String, library: LibraryData, linked: List<String>, close: () -> Unit, change: (List<String>) -> Unit
) {
    CardSheet(title, close) {
        val choices = library.items.filter { it.kind == Kind.Book }
        if (choices.isEmpty()) Text("暂无世界书", color = Muted)
        for (item in choices) CheckRow(item.title, item.id in linked) { checked ->
            change(if (checked) linked + item.id else linked - item.id)
        }
        TextButton(close, Modifier.align(Alignment.End)) { Text("完成") }
    }
}
