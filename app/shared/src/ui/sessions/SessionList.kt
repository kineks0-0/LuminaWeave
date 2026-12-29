package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Heading
import io.github.kineks0_0.luminaweave.ui.components.MenuArrow
import io.github.kineks0_0.luminaweave.ui.components.MoreButton
import io.github.kineks0_0.luminaweave.ui.components.PopupMenu
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.components.SearchRow
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.data.local.conversation.SessionPreview
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal class SessionPage(val rows: List<Pair<Conversation, String?>>, val more: Boolean, val loading: Boolean, val next: () -> Unit)

@Composable
internal fun sessionPage(
    state: AppState, query: String, role: String?, initialLimit: Int = 30, active: Boolean = true
): SessionPage =
    key(query, role) {
        var limit by remember { mutableIntStateOf(initialLimit) }
        var page by remember { mutableStateOf<List<SessionPreview>?>(null) }
        var local by remember { mutableStateOf(!state.persistent) }
        LaunchedEffect(limit, active) {
            if (!active) return@LaunchedEffect
            state.sessionPage(query, role, limit + 1)?.collect { page = it } ?: run { local = true }
        }
        val sessions = state.sessions
        val byId = remember(sessions, local) { if (local) emptyMap() else sessions.associateBy { it.id } }
        val rows = remember(page, sessions, limit, local) {
            if (local) sessions.asSequence().filter {
                (role == null || it.role.id == role) &&
                    (it.title.contains(query, true) || it.role.title.contains(query, true))
            }.take(limit + 1).map { it to null }.toList()
            else {
                page.orEmpty().mapNotNull { row -> byId[row.id]?.let { it to row.preview } }
            }
        }
        SessionPage(rows.take(limit), rows.size > limit, !local && page == null) { limit += 30 }
    }

@Composable
internal fun SessionList(state: AppState, scroll: LazyListState) {
    Column {
        Column(Modifier.padding(horizontal = PageInset)) { Heading(state, Tab.Sessions) { ImportChatButton(state) } }
        val showSearch by produceState(false) { withFrameNanos { value = true } }
        if (!showSearch) return@Column
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = PageInset)) {
            val stacked = maxWidth < with(LocalDensity.current) { 300.sp.toDp() }
            Column(horizontalAlignment = Alignment.End) {
                SearchRow("搜索会话", state.search, {
                    state.search = it
                    scroll.requestScrollToItem(0)
                }) {
                    if (!stacked) RoleFilter(state, scroll, Modifier.widthIn(max = 140.dp))
                }
                if (stacked) RoleFilter(state, scroll)
            }
        }
        val role = state.filter?.id
        val limit = remember(scroll) { scroll.firstVisibleItemIndex + 30 }
        // 离屏保留已排版的会话，停止订阅消息写入引起的数据库更新。
        val page = sessionPage(state, state.search, role, limit, active = state.tab == Tab.Sessions)
        val today = remember(state.tab) { Calendar.getInstance()[Calendar.DAY_OF_YEAR] }
        if (page.loading) return@Column
        // 淡入时先排 3 行，再排到 6 行，最后填满视口。恢复滚动位置时直接使用完整分页。
        var initialRows by remember(state.search, role) {
            mutableStateOf(if (page.rows.size > 3 && scroll.firstVisibleItemIndex == 0) 3 else null)
        }
        if (initialRows != null) LaunchedEffect(state.search, role) {
            if (page.rows.size > 6) withFrameNanos { initialRows = 6 }
            withFrameNanos { initialRows = null }
        }
        // 选中底色向两侧延伸，行内头像仍与标题和搜索框对齐。
        LazyColumn(state = scroll, contentPadding = ListContentPadding) {
            if (page.rows.isEmpty()) item { Text(if (state.sessions.isEmpty()) "暂无会话" else "没有找到会话", Modifier.padding(IconGap), color = Muted) }
            items(initialRows?.let { page.rows.take(it) } ?: page.rows, key = { it.first.id }) { (chat, preview) ->
                val time = remember(chat.time, today) { recentTime(chat.time) }
                ChatRow(state, chat, time = time, preview = preview)
            }
            if (initialRows == null && page.more) item { LaunchedEffect(page.rows.size) { page.next() } }
        }
    }
}

@Composable
private fun RoleFilter(state: AppState, scroll: LazyListState, modifier: Modifier = Modifier) {
    var selecting by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton({ selecting = true },
            contentPadding = PaddingValues(start = IconGap)) {
            Text(state.filter?.title ?: "全部角色", Modifier.weight(1f, fill = false),
                fontSize = ValueTextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
            MenuArrow(selecting, size = IconSizes.Compact)
        }
        PopupMenu(selecting, { selecting = false }) {
            for (role in listOf(null) + state.library.roles) {
                Option(role?.title ?: "全部角色", role == state.filter) {
                    state.filter = role
                    scroll.requestScrollToItem(0)
                }
            }
        }
    }
}

@Composable
internal fun ChatRow(state: AppState, chat: Conversation, showPortrait: Boolean = true,
                    time: String? = null, compact: Boolean = false, preview: String? = null, close: () -> Unit = {}) {
    var expanded by remember(chat.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(SessionRadius))
            .background(if (chat == state.currentOrNull) Soft else Color.Transparent)
            .combinedClickable(onClick = { state.requestOpen(chat); close() }, onLongClick = { expanded = true })
            .padding(horizontal = IconGap, vertical = if (compact) 6.dp else RowPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 侧栏沿用列表的解码尺寸，切页时复用同一张头像。
        if (showPortrait) Portrait(
            chat.role, Modifier.padding(end = IconGap).size(if (compact) 36.dp else ListPortraitSize).clip(CircleShape),
            decodeSize = if (compact) ListPortraitSize else null
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.title, Modifier.weight(1f), fontWeight = Title, style = RowTextStyle,
                    overflow = TextOverflow.Ellipsis, maxLines = 1)
                if (time != null) Text(time, Modifier.padding(start = IconGap), style = NoteTextStyle)
            }
            val message = chat.sessionPreview ?: preview ?: "暂无消息"
            if (compact) {
                Text(message.trim().replace('\n', ' ').ifBlank { "暂无消息" }, style = NoteTextStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Text(message, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = SecondaryInk, fontSize = ValueTextSize)
            }
        }
        Box {
            MoreButton("管理${chat.title}") { expanded = true }
            PopupMenu(expanded, { expanded = false }, overIcon = true) {
                ActionItem("重命名", AppIcons.Edit) { state.renamingChat = chat }
                ActionItem("复制会话", AppIcons.Copy, enabled = !chat.busy && !state.saving && !state.storageFailed) {
                    state.copyChat(chat)
                    close()
                }
                ActionItem("导出聊天记录", AppIcons.Document, enabled = !chat.busy) { state.exportingChat = chat }
                Divider()
                ActionItem("删除会话", AppIcons.Delete, destructive = true) { state.deletingChat = chat }
            }
        }
    }
}

// 旧版示例会话的时间为显示文本，新打开的会话按本地时区展示。
private fun recentTime(value: String): String {
    val millis = value.toLongOrNull() ?: return value
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    val now = Calendar.getInstance()
    val date = day.format(millis)
    if (date == day.format(now.time)) return SimpleDateFormat("HH:mm", Locale.getDefault()).format(millis)
    now.add(Calendar.DAY_OF_YEAR, -1)
    return if (date == day.format(now.time)) "昨天" else date.takeLast(5).replace('-', '/')
}
