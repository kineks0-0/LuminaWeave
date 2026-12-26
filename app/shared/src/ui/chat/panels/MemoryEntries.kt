package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.sdk.Change
import io.github.kineks0_0.luminaweave.sdk.Fact
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun MemoryEntries(state: AppState) {
    val chat = state.current
    val log = state.plugins.native.log(chat)
    val position = log.position(chat)
    val scope = rememberCoroutineScope()
    val path = position.path
    var editing by remember(chat, path) { mutableStateOf<Fact?>(null) }
    var text by remember(chat, path) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun edit(fact: Fact?) {
        editing = fact
        text = fact?.content.orEmpty()
        error = false
    }
    fun save(change: Change) {
        saving = true
        scope.launch {
            if (log.append(path, listOf(change))) edit(null) else error = true
            saving = false
        }
    }
    val enabled = path.isNotEmpty() && !chat.busy && !saving
    if (position.references > 1) Text("此位置由 ${position.references} 个分支共用", style = NoteTextStyle)
    for (entry in position.entries) {
        val fact = entry.fact
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f).clickable(enabled) { edit(fact) }.padding(vertical = RowPadding)) {
                Text(fact.content, style = RowTextStyle)
                Text(entry.origin, style = NoteTextStyle)
            }
            TextButton({ save(Change(fact.id, null)) }, enabled = enabled) { Text("遗忘") }
        }
    }
    if (path.isEmpty()) {
        Text("对话开始后可添加记忆", style = SectionTextStyle)
        return
    }
    AppTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(if (editing == null) "新增记忆" else "修改记忆") })
    if (error) Text("保存失败，请重试", color = MaterialTheme.colorScheme.error)
    Row {
        if (editing != null) TextButton({ edit(null) }, enabled = !saving) { Text("取消") }
        TextButton({ save(Change(editing?.id, text.trim())) }, enabled = enabled && text.isNotBlank()) { Text("保存") }
    }
}
