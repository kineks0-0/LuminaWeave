package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.ConfiguredModels
import io.github.kineks0_0.luminaweave.ui.settings.NumberSetting
import kotlinx.coroutines.launch
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun MemoryModelPicker(
    state: AppState, title: String, selected: String?, back: (() -> Unit)? = null, select: (String?) -> Unit
) {
    PanelTitle(title, back)
    PanelRow(AppIcons.HardDrive, "跟随聊天模型", selected = selected == null) { select(null) }
    ConfiguredModels(state.library, selected) { _, model -> select(model.id) }
}

@Composable
internal fun MemoryPanel(state: AppState, go: (Panel?) -> Unit) {
    val chat = state.current
    val branch = chat.active
    val summary = chat.summary
    val count = chat.messages.size
    val settings = state.library.settingsFor(chat.preset)
    val model = chat.memory.model
    val positions = chat.uncoveredIndices
    val available = positions.size - if (positions.lastOrNull()?.let { chat.messages[it].fromUser } == true) 1 else 0
    val working = branch.compression?.result?.isActive == true
    val scope = rememberCoroutineScope()
    var editing by remember(summary) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    PanelTitle("记忆与摘要") { go(Panel.Options) }
    if (summary != null) {
        Text(summary.label, fontWeight = Title)
        if (editing) {
            var text by remember { mutableStateOf(summary.text) }
            AppTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 12.dp), minLines = 4, maxLines = 10)
            Row {
                TextButton({ editing = false }, enabled = !saving) { Text("取消") }
                TextButton({
                    saving = true
                    scope.launch {
                        if (chat.memory.edit(branch, count, summary, text)) editing = false
                        saving = false
                    }
                }, enabled = text.isNotBlank() && !saving) { Text("保存") }
            }
            return
        }
        Text(summary.text, Modifier.padding(top = 10.dp), lineHeight = SummaryTextStyle.lineHeight)
        Row {
            TextButton({ editing = true }, enabled = !working && !chat.busy) { Text("编辑") }
            TextButton({ state.regenerateSummary(); go(null) }, enabled = model != null && !working && !chat.busy) {
                Text("重新生成")
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp))
    }
    when {
        working -> Text("正在压缩记忆…", color = Muted)
        !settings.history -> Text("当前预设已关闭聊天历史", color = Muted)
        model == null -> Text("请先在设置中配置聊天模型或记忆压缩模型", color = Muted)
        available <= 0 -> Text("暂无可压缩的历史消息", color = Muted)
        else -> {
            var keep by remember(available) { mutableIntStateOf(minOf(settings.retentionTarget(), available - 1)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("记忆压缩模型")
                Text(state.library.modelLabel(model.id).orEmpty(), Modifier.weight(1f).padding(start = IconGap),
                    color = Muted, textAlign = TextAlign.End)
            }
            NumberSetting("本次保留最近原文", keep, 0) { keep = it }
            val valid = keep < available && keep < settings.historyLimit
            if (!valid) Text("保留条数需小于待压缩消息数和历史上限", color = Muted)
            PrimaryButton({ state.compress(keep); go(null) }, Modifier.fillMaxWidth().height(ItemHeight),
                enabled = valid && !chat.busy) { Text(if (summary == null) "压缩记忆" else "继续压缩", fontSize = RowTextStyle.fontSize) }
        }
    }
}
