package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.memory.currentPlace
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.summary.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.settings.model.ConfiguredModels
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
    val initial = remember(chat) { state.memorySummary }
    val pager = rememberTabPagerState(3, initialPage = if (target == null && initial == null) 0 else 1)
    val history by remember(chat, branch) { derivedStateOf { chat.memory.history() } }
    val browser = remember(chat, branch, branch.memoryVersion) { MemoryBrowser(state) }
    val journal = remember(chat, branch, branch.memoryVersion, chat.historyPosition) { MemoryJournal() }
    var trial by remember(journal) { mutableStateOf(false) }
    val detail = (if (trial) "试问一句" else journal.title).takeIf { pager.currentPage == 2 }
    val up: (() -> Unit)? = when {
        pager.currentPage == 2 && trial -> { { trial = false } }
        detail != null -> journal::back
        pager.currentPage == 2 && browser.levelTitle != null -> browser::goUp
        else -> null
    }
    if (up != null && LocalNavigationEventDispatcherOwner.current != null) {
        NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) { up() }
    }
    var preview by remember(branch, chat.historyPosition) { mutableStateOf<RecompressionTarget?>(null) }
    val working = branch.compression?.result?.isActive == true || branch.organizing != null
    val status = branch.recompression.takeUnless { chat.inHistory }
    LaunchedEffect(chat) {
        if (!chat.inHistory && initial != null && initial in history.current) preview = RecompressionTarget(initial)
    }
    preview?.let { RecompressionPreview(state, history, it, !working) { preview = null } }
    fun visit(index: Int) {
        chat.select(branch, history.context.path[index].id)
        go(null)
    }
    Column(Modifier.fillMaxSize()) {
        PanelHeading(detail ?: "会话记忆", up ?: back, Modifier.padding(horizontal = PageInset))
        UnderlineTabs(listOf("概览", "阶段摘要", "长期记忆"), pager, edgePadding = PageInset, fixed = true)
        if (working || branch.compression?.error != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = PageInset), verticalAlignment = Alignment.CenterVertically
        ) {
            val label = when {
                status is RecompressionStatus.Running -> status.label
                working -> "正在整理记忆…"
                else -> branch.compression?.error.orEmpty()
            }
            Text(label, Modifier.weight(1f), style = SectionTextStyle)
            if (working) TextButton({ branch.organizing?.cancel() ?: branch.compression?.result?.cancel() }) { Text("停止") }
            else TextButton({ state.retryCompression() }) { Text("重试") }
        }
        if (!working && status != null) RecompressionResult(history, status)
        else if (!working && branch.recompression == null) branch.memoryError?.let {
            Text(it, Modifier.padding(horizontal = PageInset), style = NoteTextStyle)
        }
        TabPager(pager, Modifier.fillMaxWidth().weight(1f)) { page ->
            if (page == 2) {
                when {
                    trial -> RecallPreviewPage(state, ::visit)
                    journal.title != null -> MemoryHistoryPage(state, journal, ::visit)
                    else -> MemoryEntries(state, browser, journal, { trial = true }, ::visit)
                }
                return@TabPager
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = PageInset, vertical = RowPadding), verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                when (page) {
                    0 -> MemoryOverview(state, history, !working, ::visit) { go(null) }
                    1 -> {
                        if (target == null) CompressionControls(state, working, go)
                        StageSummaries(state, history, target, !working, ::visit) { preview = it }
                        if (target != null) CompressionControls(state, working, go)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryOverview(state: AppState, history: SummaryHistory, idle: Boolean, visit: (Int) -> Unit, close: () -> Unit) {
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
    val messages = recent.associateBy { message -> history.context.path.indexOfLast { it.id == message.id } }
        .filterKeys { it >= end }
    val turns = messages.entries.groupBy { (index, message) ->
        if (!message.fromUser && messages[index - 1]?.fromUser == true) index - 1 else index
    }
    for (turn in turns.values) {
        Row(Modifier.fillMaxWidth().padding(vertical = Spacing.Xs.size).height(IntrinsicSize.Min)) {
            Spacer(Modifier.width(StrokeWidth.Strong).fillMaxHeight().background(Soft))
            Column(Modifier.weight(1f).padding(start = Spacing.Lg.size),
                verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                for ((index, message) in turn) {
                    Column(Modifier.fillMaxWidth().clickable { visit(index) }.heightIn(min = TouchTarget)
                        .padding(vertical = Spacing.Xs.size)) {
                        val speaker = if (message.fromUser) "我" else chat.role.title
                        Text("$speaker · 第 ${index + 1} 条", Modifier.padding(bottom = Spacing.Xs.size), style = NoteTextStyle)
                        Text(message.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" "),
                            style = SummaryTextStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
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
        PanelRow(AppIcons.Document, "此地往事", place.fields["name"].orEmpty()) { showEvents = true }
        if (showEvents) SheetDetail("此地往事", { showEvents = false }) {
            PlaceEvents(history, position.eventsAt(place.id), visit)
        }
    }
    if (inventory != null) {
        PanelRow(AppIcons.Backpack, "背包", "${inventory.items.size} 种") { showItems = true }
        if (showItems) SheetDetail("背包", { showItems = false }) { InventoryContent(chat, inventory, close) }
    }
}

internal data class MemoryRange(
    val label: String, val detail: String, val value: Int, val actionable: Boolean = true, val menuDetail: String = detail
)

internal enum class MemoryActionLayout { Full, Centered, Inline }

@Composable
internal fun MemoryAction(
    title: String, options: List<MemoryRange>, enabled: Boolean,
    layout: MemoryActionLayout = MemoryActionLayout.Full, run: (Int) -> Unit
) {
    var selected by remember(options) { mutableStateOf(options.first()) }
    var adjusting by remember { mutableStateOf(false) }
    val centered = layout == MemoryActionLayout.Centered
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(selected.detail, Modifier.weight(1f, fill = !centered), style = if (centered) NoteTextStyle else SectionTextStyle)
        if (options.size > 1) TextButton({ adjusting = true }) { Text("调整范围") }
        if (layout == MemoryActionLayout.Inline) TextButton({ run(selected.value) }, enabled = enabled) { Text(title) }
    }
    if (adjusting) CardSheet("调整范围", { adjusting = false }) {
        for (option in options) PanelRow(AppIcons.ListChecks, option.label, option.menuDetail,
            selected = option == selected, showChevron = false) {
            selected = option
            adjusting = false
        }
    }
    if (layout != MemoryActionLayout.Inline && selected.actionable) {
        val button = if (centered) Modifier.padding(top = SheetInset, bottom = Spacing.Xs.size)
            .widthIn(min = 165.dp).heightIn(min = TouchTarget) else Modifier.fillMaxWidth().height(ItemHeight)
        PrimaryButton({ run(selected.value) }, button, enabled = enabled) {
            Text(title, fontSize = if (centered) ValueTextSize else RowTextStyle.fontSize)
        }
    }
}

@Composable
private fun CompressionControls(state: AppState, working: Boolean, go: (Panel?) -> Unit) {
    val chat = state.current
    val settings = state.library.settingsFor(chat.preset)
    val model = chat.memory.model
    when {
        working -> Unit
        !settings.history -> Text("当前预设已关闭聊天历史", color = Muted)
        model == null -> Text("请先在设置中配置聊天模型或记忆压缩模型", color = Muted)
        else -> {
            val plan by remember(chat) { derivedStateOf { chat.promptPlan(input = "") } }
            val preview by produceState<List<Conversation.CompressionRange>?>(null, plan, model, chat.memory.chatModel, Tokenizers.revision) {
                value = null
                value = chat.compressionRanges(plan)
            }
            val ranges = preview ?: return
            if (ranges.isEmpty()) {
                Text("暂无可压缩的历史消息", color = Muted)
                return
            }
            val options = ranges.mapIndexed { index, range ->
                val label = when {
                    index == 0 -> "跟随预设"
                    range.target == 0 -> "全部压缩"
                    else -> "保留最近 ${range.target} 条"
                }
                val detail = when {
                    range.compress == 0 -> "暂无需压缩"
                    range.keep == 0 -> "压缩 ${range.compress} 条"
                    else -> "压缩 ${range.compress} 条，保留 ${range.keep} 条"
                }
                MemoryRange(label, detail, range.target, range.compress > 0,
                    if (index > 0 && range.target == range.keep) "压缩 ${range.compress} 条" else detail)
            }
            MemoryAction(if (chat.summary == null) "压缩记忆" else "继续压缩", options, !chat.busy) {
                state.compress(it)
                go(null)
            }
        }
    }
}
