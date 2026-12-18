package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.TavernSession
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.serialization.json.*

// 调试值按需显示，不把聊天内容和变量值写到日志里。
internal fun variableRows(current: JsonElement?, before: JsonElement?, changes: Boolean) = buildList {
    fun visit(path: String, value: JsonElement?, previous: JsonElement?) {
        if (changes && value == previous) return
        if (value is JsonObject || previous is JsonObject && value == null) {
            val items = value.orEmpty()
            val old = (previous as? JsonObject).orEmpty()
            val keys = if (changes) items.keys + old.keys else items.keys
            for (key in keys) visit(if (path.isEmpty()) key else "$path.$key", items[key], old[key])
        } else {
            val text = value?.toString() ?: "已删除"
            add(path to if (!changes || previous == null) text else "$previous → $text")
        }
    }
    visit("", current, before)
}

@Composable
internal fun TavernVariablePage(session: TavernSession, close: () -> Unit) {
    val path = session.chat.storyPath
    val frames = session.branch.tavernFrames
    var floor by remember(session) { mutableIntStateOf(path.lastIndex) }
    val index = floor.coerceAtMost(path.lastIndex)
    var changes by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val data = frames.stat(path.getOrNull(index))
    val before = frames.stat(path.getOrNull(index - 1))
    val rows = remember(data, before, changes) { variableRows(data, before, changes) }
    DetailPage("MVU 变量", close, actions = {
        TextButton({ changes = !changes }) { Text(if (changes) "查看全部" else "只看变化") }
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ floor = index - 1 }, enabled = index >= 0) { Text("上一楼") }
            Text(if (index < 0) "初始值" else "第 $index 楼", style = RowTextStyle)
            TextButton({ floor = index + 1 }, enabled = index < path.lastIndex) { Text("下一楼") }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("筛选变量路径") })
        if (rows.isEmpty()) Text(if (changes) "没有变化" else "暂无变量", style = NoteTextStyle)
        LazyColumn {
            items(rows.filter { it.first.contains(query.trim(), ignoreCase = true) }) { (name, value) ->
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text(name, style = NoteTextStyle, color = Muted)
                        Text(value, style = RowTextStyle)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
