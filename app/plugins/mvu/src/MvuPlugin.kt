package io.github.kineks0_0.luminaweave.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.sdk.PluginCache
import io.github.kineks0_0.luminaweave.sdk.VariableEngine
import io.github.kineks0_0.luminaweave.sdk.VariablePlugin
import kotlinx.serialization.json.*

object MvuPlugin : VariablePlugin {
    override val id = "luminaweave.mvu"
    override val name = "MVU 状态面板"
    override fun engine(cache: PluginCache?): VariableEngine = MvuEngine(cache)

    @Composable
    override fun Panel(current: JsonObject?, previous: JsonObject?) {
        var changes by remember { mutableStateOf(false) }
        val rows = remember(current, previous, changes) { rows(current, previous, changes) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp)) {
            item {
                TextButton({ changes = !changes }) { Text(if (changes) "查看全部" else "只看变化") }
            }
            if (rows.isEmpty()) item {
                Text(if (changes) "没有变化" else "暂无变量", style = MaterialTheme.typography.bodySmall)
            }
            items(rows) { (path, value) ->
                Text(path, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Text(value, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    fun rows(current: JsonElement?, before: JsonElement?, changes: Boolean) = buildList {
        fun visit(path: String, value: JsonElement?, previous: JsonElement?) {
            if (changes && value == previous) return
            if (value is JsonObject || previous is JsonObject && value == null) {
                val items = value.orEmpty()
                val old = (previous as? JsonObject).orEmpty()
                val keys = if (changes) items.keys + old.keys else items.keys
                for (key in keys) visit(if (path.isEmpty()) key else "$path.$key", items[key], old[key])
            } else if (path.isNotEmpty()) {
                val text = value?.toString() ?: "已删除"
                add(path to if (!changes || previous == null) text else "$previous → $text")
            }
        }
        visit("", current, before)
    }
}
