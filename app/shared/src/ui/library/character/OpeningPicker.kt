package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpeningPicker(
    values: List<String>, selected: Int, select: (Int) -> Unit,
    add: (() -> Unit)? = null, remove: ((Int) -> Unit)? = null, default: Int = selected
) {
    var visible by remember { mutableStateOf(false) }
    TextButton({ visible = true }) {
        Text("${selected + 1} / ${values.size}")
        Glyph(AppIcons.ChevronDown, "选择开场白", IconSizes.Compact)
    }
    if (visible) PanelSheet(onDismissRequest = { visible = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.Xl.size, vertical = 10.dp)) {
            Text(if (add == null) "选择开场白" else "选择默认开场白",
                Modifier.align(Alignment.CenterHorizontally), style = LocalTextStyle.current.merge(SheetTitleStyle))
            values.forEachIndexed { index, value ->
                Row(Modifier.fillMaxWidth().clickable { select(index); visible = false }.padding(vertical = Spacing.Lg.size),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("开场白 ${index + 1}" + if (index == default) " · 默认" else "", color = Muted, fontSize = NoteTextStyle.fontSize)
                        Text(value.ifBlank { "无开场白" }, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = ExcerptTextStyle.lineHeight)
                    }
                    if (index == selected) Glyph(AppIcons.Check, "已选中", IconSizes.Medium)
                    if (remove != null && (values.size > 1 || value.isNotBlank())) {
                        IconButton({ remove(index); visible = false }) {
                            Glyph(AppIcons.Delete, "删除开场白 ${index + 1}", IconSizes.Compact)
                        }
                    }
                }
            }
            if (add != null) TextButton({ add(); visible = false }) {
                Glyph(AppIcons.Plus, size = IconSizes.Compact)
                Text("新增开场白", Modifier.padding(start = Spacing.Sm.size))
            }
        }
    }
}
