package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.memory.RecallPreview
import io.github.kineks0_0.luminaweave.app.plugins.memory.previewRecall
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn

@Composable
internal fun RecallPreviewPage(state: AppState, visit: (Int) -> Unit) {
    val host = state.plugins.native
    val chat = state.current
    val focus = LocalFocusManager.current
    var question by remember { mutableStateOf(chat.draft) }
    var submitted by remember(chat.scripts, chat.library.settingsFor(chat.preset), chat.memory.chatModel,
        host.log(chat).lastSequence) { mutableStateOf<String?>(null) }
    val preview = submitted?.let { query ->
        key(query) {
            produceState<RecallPreview?>(null) {
                snapshotFlow {
                    Tokenizers.revision
                    host.previewRecall(chat, query)
                }.flowOn(Dispatchers.Default).collect { value = it }
            }.value
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = PageInset)) {
        AppTextField(question, { question = it; submitted = null },
            Modifier.fillMaxWidth().padding(top = RowPadding), label = { Text("试问内容") }, maxLines = 3)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val skipped = buildList {
                addAll(preview?.skipped.orEmpty())
                if (preview != null && state.tavern.session?.scriptsAuthorized == true) add("酒馆脚本")
            }
            val hint = if (skipped.isEmpty()) "仅在本地预演，不发送消息" else "本地预演，不含${skipped.joinToString("、")}"
            Text(hint, Modifier.weight(1f), style = NoteTextStyle)
            TextButton({
                focus.clearFocus()
                submitted = question.trim()
            }, enabled = question.isNotBlank()) { Text("试问") }
        }
        if (preview != null) RecallResults(preview, visit)
        else if (submitted != null) Text("正在试问…", style = SectionTextStyle)
    }
}

@Composable
private fun RecallResults(result: RecallPreview, visit: (Int) -> Unit) {
    result.notice?.let { Text(it, style = SectionTextStyle) }
    val groups = listOf("会带入" to result.included, "已在前文" to result.inHistory, "未带入" to result.omitted)
        .filter { it.second.isNotEmpty() }
    if (groups.isEmpty()) return
    var selected by remember(result) { mutableIntStateOf(0) }
    fun label(index: Int) = "${groups[index].first} ${groups[index].second.size}"
    if (groups.size == 1) {
        Text(label(0), Modifier.padding(vertical = RowPadding), style = RowTextStyle, fontWeight = Title)
    } else SegmentedTabs(selected, groups.size.toFloat()) {
        for (i in groups.indices) SegmentTab(label(i), selected == i) { selected = i }
    }
    key(selected) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = PageInset)) {
            items(groups[selected].second) { item ->
                Column(Modifier.fillMaxWidth().padding(top = Spacing.Sm.size),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
                    Text(item.title, style = TypeScale.Label, fontWeight = Title)
                    Text(item.content, style = SummaryTextStyle)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.reason, Modifier.weight(1f), style = NoteTextStyle)
                        MemorySourceButton(item.origin) { visit(item.source) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
