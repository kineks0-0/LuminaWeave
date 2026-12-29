package io.github.kineks0_0.luminaweave.ui.chat.panels.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.memory.*
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.sdk.Fact
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MemoryJournal {
    var changes by mutableStateOf(false)
    var path by mutableStateOf<String?>(null)
    val title get() = when {
        path != null -> "历史版本"
        changes -> "变更记录"
        else -> null
    }
    val scroll = LazyListState()
    fun back() {
        if (path != null) path = null else changes = false
    }
}

@Composable
internal fun MemoryHistoryPage(state: AppState, journal: MemoryJournal, visit: (Int) -> Unit) {
    val chat = state.current
    val log = state.plugins.native.log(chat)
    val position = log.position(chat)
    val history = key(journal, position) {
        produceState<MemoryHistory?>(null) {
            value = withContext(Dispatchers.Default) { log.history(position) }
        }.value
    }
    val path = journal.path
    val page = Modifier.fillMaxSize().padding(horizontal = PageInset)
    when {
        history == null -> Text("正在读取…", page, style = SectionTextStyle)
        path != null -> {
            val enabled = !chat.busy && chat.active.organizing == null && chat.active.compression?.result?.isActive != true
            PathVersions(page, history, path, enabled, visit) { log.restore(chat, history, it) }
        }
        history.revisions.isEmpty() -> Text("暂无变更记录", page, style = SectionTextStyle)
        else -> {
            val turns = remember(history) { history.turns() }
            LazyColumn(page, state = journal.scroll, contentPadding = PaddingValues(bottom = PageInset)) {
                for (turn in turns) {
                    item {
                        Text("第 ${turn.number} 轮 · ${MemorySource(turn.range).label}",
                            Modifier.padding(vertical = RowPadding), style = RowTextStyle, fontWeight = Title)
                    }
                    items(turn.changes, key = { it.sequence }) { revision ->
                        ChangeRow(position, revision, visit) { journal.path = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChangeRow(position: MemoryPosition, revision: MemoryRevision, visit: (Int) -> Unit, versions: (String) -> Unit) {
    val old = revision.before
    val new = revision.after
    val fact = new ?: checkNotNull(old)
    val schema = position.schemas[fact.table]
    fun Fact.address() = directory.ifEmpty { "未分类" }
    val address = when {
        old != null && new != null && old.directory != new.directory -> "${old.address()} → ${new.address()}"
        schema != null && fact.directory.isEmpty() -> null
        else -> fact.address()
    }
    val label = listOfNotNull(revision.action, schema?.label, address)
    Column(Modifier.fillMaxWidth().padding(top = Spacing.Sm.size), verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
        Text(label.joinToString(" · "), style = TypeScale.Label, fontWeight = Title)
        when {
            revision.replaced != null && old != null && new != null ->
                MovePreview(old, revision.replaced.content, new.content)
            old != null && new != null && old.content != new.content -> {
                MemoryText("变更前", old.content)
                MemoryText("变更后", new.content)
            }
            else -> Text(fact.content, style = SummaryTextStyle)
        }
        val paths = listOfNotNull(old?.uniquePath, new?.uniquePath).distinct()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Origin(revision, visit) }
            if (paths.size == 1) TextButton({ versions(paths.single()) }) { Text("历史版本") }
        }
        if (paths.size > 1) for (path in paths) {
            TextButton({ versions(path) }) { Text("历史版本 · $path") }
        }
        HorizontalDivider()
    }
}

@Composable
private fun Origin(revision: MemoryRevision, visit: (Int) -> Unit) {
    val label = when {
        revision.manual -> "手动 · 第 ${revision.recordedAt} 条"
        revision.source != null -> "提取 · ${revision.source.label}"
        else -> "记录于第 ${revision.recordedAt} 条"
    }
    MemorySourceButton(label) { visit(revision.source?.range?.first ?: revision.recordedAt - 1) }
}

@Composable
private fun PathVersions(
    modifier: Modifier, history: MemoryHistory, path: String, enabled: Boolean,
    visit: (Int) -> Unit, restore: suspend (MemoryRevision) -> Boolean
) {
    val position = history.position
    val versions = remember(history, path) { history.versions(path) }
    val current = position.entries.firstOrNull { it.fact.uniquePath == path }?.fact
    var preview by remember(history, path) { mutableStateOf<MemoryRevision?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(modifier) {
        Text(path, Modifier.padding(vertical = RowPadding), style = RowTextStyle, fontWeight = Title,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (current == null) Text("此目录当前没有普通记忆", style = NoteTextStyle)
        if (error) Text("恢复失败，请重试", color = MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = PageInset)) {
            itemsIndexed(versions, key = { _, it -> it.sequence }) { index, revision ->
                val fact = checkNotNull(revision.after)
                val active = index == 0 && current != null
                val restored = revision.restoredFrom?.let { id -> versions.indexOfFirst { it.sequence == id } }
                val status = buildList {
                    add("版本 ${versions.size - index}")
                    if (active) add("当前版本")
                    if (restored != null && restored >= 0) add("恢复自版本 ${versions.size - restored}")
                    else if (!active) add(revision.action)
                }
                Text(status.joinToString(" · "), Modifier.padding(vertical = Spacing.Sm.size),
                    style = SectionTextStyle)
                Text(fact.content, style = SummaryTextStyle)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Origin(revision, visit) }
                    if (current?.content != fact.content) TextButton({ preview = revision }, enabled = enabled && !saving) {
                        Text("恢复此版")
                    }
                }
                HorizontalDivider()
            }
        }
    }
    preview?.let { revision ->
        MemoryPreview(position, path, current?.content, checkNotNull(revision.after).content, null,
            restoring = true, enabled = enabled && !saving, close = { preview = null }) {
            preview = null
            saving = true
            scope.launch {
                error = !restore(revision)
                saving = false
            }
        }
    }
}

@Composable
internal fun MemoryPreview(
    position: MemoryPosition, path: String, current: String?, next: String, from: MemoryEntry?,
    restoring: Boolean, enabled: Boolean, close: () -> Unit, confirm: () -> Unit
) {
    PanelDialog(
        onDismissRequest = close,
        title = { Text(if (restoring) "恢复此版本？" else "覆盖原记忆？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
                Text(if (from == null) path else "${from.directory.ifEmpty { "未分类" }} → $path", style = TypeScale.Label, fontWeight = Title)
                if (from != null && current != null) MovePreview(from.fact, current, next)
                else {
                    if (current != null) MemoryText("现有内容", current)
                    MemoryText(if (restoring) "恢复后" else "覆盖后", next)
                }
                val scope = if (position.references > 1) "${position.references} 个分支共用" else "当前分支"
                Text("第 ${position.path.size} 条起生效 · $scope", style = NoteTextStyle)
            }
        },
        dismissButton = { TextButton(close) { Text("取消") } },
        confirmButton = { TextButton(confirm, enabled = enabled) { Text(if (restoring) "确认恢复" else "确认覆盖") } }
    )
}

@Composable
private fun MovePreview(from: Fact, current: String, next: String) {
    if (from.content != next) MemoryText("移出前", from.content)
    MemoryText("目标原内容", current)
    MemoryText("覆盖后", next)
}

@Composable
private fun MemoryText(label: String, content: String) {
    Column {
        Text(label, style = NoteTextStyle)
        Text(content, style = SummaryTextStyle)
    }
}
