package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.currentPlace
import io.github.kineks0_0.luminaweave.app.plugins.inventory
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.settings.ConfiguredModels
import io.github.kineks0_0.luminaweave.ui.settings.NumberSetting
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun MemoryModelPicker(
    state: AppState, title: String, selected: String?, back: (() -> Unit)? = null, select: (String?) -> Unit
) {
    PanelTitle(title, back)
    PanelRow(AppIcons.HardDrive, "跟随快速模型", selected = selected == null) { select(null) }
    ConfiguredModels(state.library, selected) { _, model -> select(model.id) }
}

@Composable
internal fun MemoryPanel(state: AppState, go: (Panel?) -> Unit, back: (() -> Unit)? = null) {
    val chat = state.current
    val branch = chat.active
    val target = remember(chat, branch) { state.memoryMessage }
    val pager = rememberTabPagerState(3, initialPage = if (target == null) 0 else 1)
    val history by remember(chat, branch) { derivedStateOf { chat.memory.history() } }
    val working = branch.compression?.result?.isActive == true || branch.organizing != null
    fun visit(index: Int) {
        chat.select(branch, history.context.path[index].id)
        go(null)
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = PageInset)) { PanelTitle("会话记忆", back) }
        UnderlineTabs(listOf("概览", "阶段摘要", "长期记忆"), pager, edgePadding = PageInset, fixed = true)
        if (working || branch.compression?.error != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = PageInset), verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (working) "正在整理记忆…" else branch.compression?.error.orEmpty(), Modifier.weight(1f), style = SectionTextStyle)
            if (working) TextButton({ branch.organizing?.cancel() ?: branch.compression?.result?.cancel() }) { Text("停止") }
            else TextButton({ state.retryCompression() }) { Text("重试") }
        }
        if (!working) branch.memoryError?.let { Text(it, Modifier.padding(horizontal = PageInset), style = NoteTextStyle) }
        TabPager(pager, Modifier.fillMaxWidth().weight(1f)) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = PageInset, vertical = RowPadding), verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                when (page) {
                    0 -> MemoryOverview(state, history, !working, ::visit)
                    1 -> {
                        StageSummaries(state, history, target, !working, ::visit)
                        CompressionControls(state, working, go)
                    }
                    2 -> MemoryEntries(state, ::visit)
                }
            }
        }
    }
}

@Composable
private fun MemoryOverview(state: AppState, history: SummaryHistory, idle: Boolean, visit: (Int) -> Unit) {
    val chat = state.current
    val overview = history.overview
    val records = if (overview == null) history.selected else listOf(overview)
    val end = overview?.covered ?: history.covered
    val recent = history.context.recent(minOf(6, history.at - end))
    if (history.at == 0) {
        Text("对话开始后可在这里回顾剧情", style = SectionTextStyle)
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (overview != null) overview.label else if (records.isEmpty()) "近期进展" else "剧情回顾",
            Modifier.weight(1f), style = RowTextStyle, fontWeight = Title)
        TextButton(state::generateOverview, enabled = idle && chat.memory.model != null) {
            Text(if (overview == null) "生成完整概述" else "更新概述")
        }
    }
    for (record in records) {
        if (records.size > 1) Text(record.label, style = NoteTextStyle)
        Text(record.text, style = SummaryTextStyle)
    }
    if (history.pending.isNotEmpty()) Text("部分摘要将在下次压缩时更新", style = NoteTextStyle)
    if (recent.isNotEmpty() && records.isNotEmpty()) Text("近期进展", Modifier.padding(top = RowPadding), style = RowTextStyle, fontWeight = Title)
    for (message in recent) {
        val index = history.context.path.indexOfLast { it.id == message.id }
        if (index < end) continue
        Column(Modifier.fillMaxWidth().clickable { visit(index) }.heightIn(min = TouchTarget).padding(vertical = Spacing.Xs.size)) {
            val speaker = if (message.fromUser) "我" else chat.role.title
            Text("$speaker · 第 ${index + 1} 条", style = NoteTextStyle)
            Text(message.text, style = SummaryTextStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
    val host = state.plugins.native
    val position = host.log(chat).position(chat)
    val place = if (host.provider(chat) != null) chat.currentPlace(history.branch, history.context, position.entries.map { it.fact }) else null
    val inventory = host.inventory(chat)
    var showEvents by remember { mutableStateOf(false) }
    var showItems by remember { mutableStateOf(false) }
    if (place != null || inventory != null) HorizontalDivider()
    if (place != null) {
        val events = position.eventsAt(place.id)
        PanelRow(AppIcons.Document, "此地往事", place.fields["name"].orEmpty()) { showEvents = true }
        if (showEvents) CardSheet("此地往事", { showEvents = false }) {
            if (events.isEmpty()) Text("这里还没有记录过事件", style = SectionTextStyle)
            for (entry in events) {
                Column(Modifier.fillMaxWidth().clickable { visit(entry.source?.range?.first ?: entry.recordedAt - 1) }
                    .padding(vertical = RowPadding)) {
                    Text(listOfNotNull(entry.fact.fields["time"], entry.fact.fields["people"]).joinToString(" · ").ifBlank { entry.origin },
                        style = NoteTextStyle)
                    Text(entry.fact.fields["summary"].orEmpty(), style = RowTextStyle)
                }
            }
        }
    }
    if (inventory != null) {
        PanelRow(AppIcons.Grid, "背包", "${inventory.items.size} 种") { showItems = true }
        if (showItems) CardSheet("背包", { showItems = false }) {
            if (inventory.items.isEmpty()) Text("背包是空的", style = SectionTextStyle)
            for (item in inventory.items) {
                Row(Modifier.fillMaxWidth().heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = RowTextStyle)
                        if (item.description.isNotBlank()) Text(item.description, style = NoteTextStyle)
                    }
                    item.quantity?.let { Text("× $it", style = RowTextStyle) }
                }
            }
        }
    }
}

@Composable
private fun CompressionControls(state: AppState, working: Boolean, go: (Panel?) -> Unit) {
    val chat = state.current
    val settings = state.library.settingsFor(chat.preset)
    val model = chat.memory.model
    val positions = chat.uncoveredIndices
    val available = positions.size - if (positions.lastOrNull()?.let { chat.messages[it].fromUser } == true) 1 else 0
    when {
        working -> Unit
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
                enabled = valid && !chat.busy) { Text(if (chat.summary == null) "压缩记忆" else "继续压缩", fontSize = RowTextStyle.fontSize) }
        }
    }
}
