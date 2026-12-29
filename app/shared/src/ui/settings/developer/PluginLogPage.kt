package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.settings.plugin.TavernVariablePage
import io.github.kineks0_0.luminaweave.ui.theme.*

@Suppress("DEPRECATION")
@Composable
internal fun PluginLogPage(session: TavernSession?, close: () -> Unit) {
    var variables by remember(session) { mutableStateOf(false) }
    if (variables && session != null) {
        TavernVariablePage(session) { variables = false }
        return
    }
    val entries by PluginLog.entries.collectAsState()
    var query by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val filtered = remember(entries, query) {
        val term = query.trim()
        if (term.isEmpty()) entries else entries.filter { it.toString().contains(term, ignoreCase = true) }
    }
    DetailPage("日志查看器", close, actions = {
        Row {
            if (session != null) TextButton({ variables = true }) { Text("变量") }
            TextButton(PluginLog::clear, enabled = entries.isNotEmpty()) { Text("清空") }
        }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text("筛选插件、网页或级别") })
            TextButton({ clipboard.setText(AnnotatedString(filtered.joinToString("\n"))) },
                enabled = filtered.isNotEmpty()) { Text("复制") }
        }
        if (filtered.isEmpty()) Text(if (entries.isEmpty()) "暂无日志" else "无匹配日志",
            Modifier.padding(vertical = 16.dp), style = NoteTextStyle)
        LazyColumn {
            items(filtered) { entry ->
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("${entry.time}  ${entry.level}  ${entry.source}", style = NoteTextStyle,
                            color = if (entry.level == "ERROR") MaterialTheme.colorScheme.error else Muted)
                        Text(entry.text, style = RowTextStyle)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
