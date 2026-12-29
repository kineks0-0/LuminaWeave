package io.github.kineks0_0.luminaweave.ui.settings.storage

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.database.StorageUsage
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.llm.ResourceState
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class Group(val label: String) {
    Chats("聊天记录"), Roles("角色卡"), Images("图片资源"), Artwork("插图、背景与参考图"), Hidden("旧版空会话"), Cache("自选清理")
}

private data class Entry(val id: String, val title: String, val bytes: Long, val image: LibraryImage? = null)

private fun size(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / 1048576.0)
}

private fun entries(state: AppState, usage: StorageUsage): Map<Group, List<Entry>> {
    val library = state.library
    return buildMap {
        for (group in listOf(Group.Chats, Group.Hidden)) {
            val status = if (group == Group.Hidden) ChatStatus.Hidden else ChatStatus.Saved
            put(group, state.chats.filter { it.status == status }.map {
                Entry(it.id.toString(), it.title, usage.chats[it.id] ?: 0)
            })
        }
        put(Group.Roles, library.roles.map { Entry(it.id, it.title, usage.roles[it.id] ?: 0) })
        put(Group.Images, library.items.mapNotNull { item ->
            val bytes = usage.images[item.id] ?: return@mapNotNull null
            val source = when (item.kind) {
                Kind.Character -> library.role(item.id).avatar
                Kind.Persona -> library.profiles[item.id]?.avatar
                Kind.Book -> library.book(item).cover
                Kind.Model -> null
            }
            Entry(item.id, item.kind.label + " · " + item.title, bytes, source)
        })
        val uses = state.art.imageUses()
        val styles = state.art.styles.associate { it.id to it.name }
        val chats = state.chats.associate { it.id.toString() to it.title }
        put(Group.Artwork, usage.artwork.map { (id, bytes) ->
            val names = uses[id].orEmpty().map { row ->
                val owner = when (row.kind) {
                    "chat" -> chats[row.owner]
                    "style" -> styles[row.owner]
                    else -> library.name(row.owner)
                }
                val type = when {
                    row.id.endsWith(":wall") -> "背景"
                    row.kind == "role" -> "参考图"
                    row.kind == "style" -> "画风预设"
                    else -> "插图"
                }
                "$type · ${owner ?: row.owner}"
            }
            Entry(id, names.distinct().joinToString("、").ifEmpty { "未使用的图片" }, bytes, state.art.image(id))
        })
        put(Group.Cache, buildList {
            if (usage.renders > 0) add(Entry("renders", "消息渲染与插件缓存", usage.renders))
            if (usage.frames > 0) add(Entry("frames", "网页快照", usage.frames))
            if (usage.partial > 0) add(Entry("partial", "下载残留", usage.partial))
            for ((key, bytes) in usage.downloads) add(Entry(key.id, key.label, bytes))
        })
    }.mapValues { (_, rows) -> rows.sortedByDescending { it.bytes } }
}

@Composable
internal fun StoragePage(state: AppState) {
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var group by remember { mutableStateOf<Group?>(null) }
    var busy by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var preview by remember { mutableStateOf<Entry?>(null) }
    LaunchedEffect(Unit) {
        usage = state.storageUsage()
        busy = false
    }
    fun back() {
        if (busy) return
        if (group == null) state.panel = null else group = null
        notice = ""
    }
    DetailPage(group?.label ?: "储存管理", ::back) {
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@DetailPage
        }
        val data = usage
        if (data == null) {
            Text("无法读取储存占用")
            return@DetailPage
        }
        val groups by remember(data) { derivedStateOf { entries(state, data) } }
        val page = group
        val rows = groups[page].orEmpty()
        val chosen = rows.filter { it.id in selected }
        if (notice.isNotBlank()) Text(notice, Modifier.padding(vertical = 10.dp), color = SecondaryInk)
        if (page == null) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("本地数据", color = Muted)
                Text(size(data.total), style = MaterialTheme.typography.headlineMedium)
                val files = data.downloads.values.sum() + data.partial
                val share = (data.database * 100.0 / data.total.coerceAtLeast(1)).roundToInt()
                LinearProgressIndicator(progress = { share / 100f },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp).height(8.dp))
                Text("数据库 " + size(data.database) + " · $share%", style = NoteTextStyle)
                Text("分词资源与下载 " + size(files) + " · " + (100 - share) + "%", style = NoteTextStyle)
                Spacer(Modifier.height(22.dp))
                HorizontalDivider()
                for (key in Group.entries) {
                    val list = groups.getValue(key)
                    if (list.isEmpty() && key == Group.Hidden) continue
                    val bytes = list.sumOf { it.bytes }
                    SettingsLink(key.label, list.size.toString() + " 项 · " + size(bytes)) {
                        selected = if (key == Group.Cache) setOf("frames", "partial", "renders") else emptySet()
                        notice = ""
                        group = key
                    }
                }
                HorizontalDivider()
                SettingsLink("释放闲置空间") { confirm = true }
            }
        } else if (rows.isEmpty()) {
            Text(if (page == Group.Cache) "暂无可清理资源" else "暂无" + page.label, color = Muted)
        } else {
            if (page == Group.Cache && data.downloads.isNotEmpty()) {
                Text("移除分词器后，相关模型将改用估算。", style = NoteTextStyle)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 " + chosen.size + " 项 · " + size(chosen.sumOf { it.bytes }), Modifier.weight(1f))
                val all = chosen.size == rows.size
                TextButton({ selected = if (all) emptySet() else rows.map { it.id }.toSet() }) {
                    Text(if (all) "取消全选" else "全选")
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(rows, key = { it.id }) { row ->
                    val checked = row.id in selected
                    Row(Modifier.fillMaxWidth().clickable {
                        selected = if (checked) selected - row.id else selected + row.id
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null)
                        Spacer(Modifier.width(12.dp))
                        if (row.image != null) {
                            LibraryCover(row.title, row.image, Modifier.size(54.dp).clip(RoundedCornerShape(8.dp))
                                .clickable(onClickLabel = "预览图片") { preview = row })
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(row.title, Modifier.weight(1f).heightIn(min = 32.dp).padding(vertical = 6.dp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(size(row.bytes), color = Muted)
                    }
                }
            }
            PrimaryButton({ confirm = true }, Modifier.fillMaxWidth().padding(vertical = 12.dp), enabled = chosen.isNotEmpty()) {
                Text(if (page == Group.Cache) "清理所选" else "删除所选")
            }
        }
        preview?.let {
            AlertDialog(onDismissRequest = { preview = null }, title = { Text(it.title) },
                text = { LibraryCover(it.title, it.image, Modifier.fillMaxWidth().aspectRatio(1f)) },
                confirmButton = { TextButton({ preview = null }) { Text("关闭") } })
        }
        if (confirm) {
            val roles = state.library.roles.filter { page == Group.Roles && it.id in selected }
            StorageConfirmation(state, page, roles, chosen, { confirm = false }) { replacement ->
                confirm = false
                busy = true
                scope.launch {
                    val success = when (page) {
                        null -> state.reclaimSpace()
                        Group.Chats, Group.Hidden -> state.deleteSelection(state.chats.filter { it.id.toString() in selected })
                        Group.Roles -> state.deleteSelection(roles = roles, replacement = replacement)
                        Group.Artwork -> state.removeArtImages(selected)
                        Group.Images -> state.removeImages(state.library.items.filter { it.id in selected })
                        Group.Cache -> {
                            val renders = "renders" !in selected || state.renderStore?.clear() != false
                            val frames = "frames" !in selected || state.clearFrames()
                            val cleared = "partial" !in selected || Tokenizers.clearPartials()
                            val keys = data.downloads.keys.filter { it.id in selected }
                            for (key in keys) Tokenizers.remove(key)
                            frames && renders && cleared && keys.all { Tokenizers.state(it) == ResourceState.Missing }
                        }
                    }
                    val updated = state.storageUsage()
                    usage = updated
                    notice = when {
                        !success || updated == null -> "操作未完成，请检查可用空间或稍后重试"
                        page == null -> "已释放 " + size((data.database - updated.database).coerceAtLeast(0))
                        else -> "已处理 " + chosen.size + " 项"
                    }
                    selected = emptySet()
                    busy = false
                }
            }
        }
    }
}

@Composable
private fun StorageConfirmation(
    state: AppState, page: Group?, roles: List<Role>, chosen: List<Entry>, dismiss: () -> Unit, apply: (Role?) -> Unit
) {
    val count = chosen.size
    val related = state.chats.filter { it.role in roles }
    val sessions = related.count { it.status != ChatStatus.Draft }
    val drafts = related.count { it.status == ChatStatus.Draft && it.branches.any { b -> b.draft.isNotEmpty() } }
    val options = state.library.roles - roles.toSet()
    var cascade by remember { mutableStateOf(options.isEmpty()) }
    var replacement by remember { mutableStateOf<Role?>(null) }
    val replace = sessions > 0 && !cascade
    val action = when (page) {
        null -> "释放闲置空间"
        Group.Cache -> "清理"
        else -> "删除"
    }
    PanelDialog(onDismissRequest = dismiss,
        title = { Text(when (page) {
            null -> "$action？"
            Group.Cache -> "清理所选的 $count 项资源？"
            Group.Roles -> "删除 $count 个角色？"
            Group.Images, Group.Artwork -> "移除 $count 张图片？"
            else -> "删除 $count 个会话？"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (page) {
                    null -> Text("整理数据库需要临时磁盘空间，完成前请保持应用打开。")
                    Group.Artwork -> {
                        Text("所选图片会从以下位置移除，画风文字会保留。此操作无法撤销。")
                        for (name in chosen.map { it.title }.distinct()) Text(name, style = NoteTextStyle)
                    }
                    Group.Images -> Text("移除所选头像和封面，保留所属资料。此操作无法撤销。")
                    Group.Cache -> Text("将清理所选资源。已删除的分词器可重新下载。")
                    Group.Chats, Group.Hidden -> Text("所选会话的分支、消息和草稿将一并删除，无法撤销。")
                    Group.Roles -> {
                        if (drafts > 0) Text("将删除 $drafts 份新对话草稿。")
                        if (sessions > 0) {
                            if (options.isNotEmpty()) CheckRow("同时删除 $sessions 个关联会话", cascade) { cascade = it }
                            if (cascade) Text("将删除 $sessions 个会话及其全部分支、消息和草稿。")
                            else {
                                Text("为 $sessions 个会话选择替代角色")
                                for (role in options) Row(Modifier.fillMaxWidth().clickable { replacement = role },
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(replacement == role, { replacement = role })
                                    Text(role.title)
                                }
                            }
                        }
                        Text("删除后无法撤销。")
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = {
            TextButton({ apply(replacement.takeIf { replace }) }, enabled = !replace || replacement != null) {
                Text(if (replace) "替换并删除" else action, color = if (page == null) Ink else MaterialTheme.colorScheme.error)
            }
        })
}
