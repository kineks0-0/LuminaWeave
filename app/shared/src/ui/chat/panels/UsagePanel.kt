package io.github.kineks0_0.luminaweave.ui.chat.panels

import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.llm.budgetPart
import io.github.kineks0_0.luminaweave.domain.prompt.fragments
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun UsagePanel(state: AppState, go: (Panel?) -> Unit) {
    PanelTitle("查看占用")
    val chat = state.current
    val model = chat.memory.chatModel ?: return
    val parts = chat.preview.parts
    val usage by produceState<List<Int>?>(null, parts, model, Tokenizers.revision) {
        value = withContext(Dispatchers.Default) {
            val fixed = countInput(model, emptyList()).total
            parts.indices.map { countInput(model, listOf(parts.budgetPart(it))).total - fixed } + fixed
        }
    }
    val counts = usage ?: return
    val total = counts.sum()
    val unit = state.library.tokenUnit
    Text("预计输入 ${unit.format(total)} / ${unit.format(model.inputLimit)}", style = LocalTextStyle.current.merge(SubheadingStyle))
    if (total > model.inputLimit) Text("超出 ${unit.format(total - model.inputLimit)}", color = MaterialTheme.colorScheme.error)
    val groups = parts.indices.groupBy { i ->
        val source = parts[i].source
        when {
            source.startsWith("世界书") -> "世界书"
            source.startsWith("消息 ") -> "聊天历史"
            else -> source
        }
    }
    var expanded by remember { mutableStateOf(false) }
    for ((source, indices) in groups) {
        val books = source == "世界书"
        val click = if (books) Modifier.clickable { expanded = !expanded } else Modifier
        Row(Modifier.fillMaxWidth().then(click).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(source, Modifier.weight(1f))
            Text(unit.format(indices.sumOf { counts[it] }))
            if (books) DisclosureArrow(expanded)
        }
        if (books) Expandable(expanded) {
            for (i in indices) {
                Row(Modifier.fillMaxWidth().clickable {
                    state.previewSource = parts.fragments().indexOfFirst { it.position == i }
                    go(Panel.Preview)
                }.padding(start = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(parts[i].source.substringAfter(" · "), Modifier.weight(1f), color = Muted)
                    Text(unit.format(counts[i]), color = Muted)
                    Glyph(AppIcons.ChevronRight, size = 18)
                }
            }
        }
    }
    Row(Modifier.padding(vertical = 10.dp)) {
        Text("请求格式", Modifier.weight(1f), color = Muted)
        Text(unit.format(counts.last()), color = Muted)
    }
    TextButton({ go(null) }, Modifier.fillMaxWidth()) { Text("返回修改") }
}
