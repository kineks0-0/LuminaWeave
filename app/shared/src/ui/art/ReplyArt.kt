package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.platform.portraitPng
import io.github.kineks0_0.luminaweave.platform.rememberFileWriter
import io.github.kineks0_0.luminaweave.ui.chat.components.ChatHint
import io.github.kineks0_0.luminaweave.ui.chat.components.HintRow
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun ReplyArt(chat: Conversation, message: ChatMessage) {
    val state = LocalArtState.current ?: return
    val tasks = state.imageTasks
    val art = state.art
    val key = chat.id to message.id
    tasks.errors[key]?.let { hint ->
        HintRow {
            Text(hint, Modifier.weight(1f), style = NoteTextStyle)
            TextButton({ tasks.errors.remove(key) }) { Text("关闭") }
        }
    }
    val images = art.list(chat.id, message.id)
    if (images.isEmpty()) return
    val (current, old) = images.partition { it.revision == message.contentRevision }
    var showOld by remember(message.contentRevision) { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Illustration?>(null) }
    var redraw by remember { mutableStateOf<Illustration?>(null) }
    if (old.isNotEmpty()) TextButton({ showOld = !showOld }) {
        ChatHint { Text(if (showOld) "返回当前插图" else "编辑前插图 · ${old.size}") }
    }
    val visible = if (showOld && old.isNotEmpty()) old else current
    if (visible.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(visible, key = { it.id }) { item ->
            val frame = Modifier.fillParentMaxWidth(if (visible.size == 1) 1f else .82f).height(224.dp)
                .clip(RoundedCornerShape(PanelRadius)).background(Quiet)
            if (item.image.isNotBlank()) {
                Picture(art.image(item.image), frame.clickable { selected = item })
            } else Column(frame, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (item.pending) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    TextButton({ tasks.cancel(item) }) { Text("取消生成") }
                } else {
                    Text(item.error, style = NoteTextStyle)
                    Row {
                        TextButton({ redraw = item }) { Text("重试") }
                        TextButton({ art.delete(item) }) { Text("移除") }
                    }
                }
            }
        }
    }
    selected?.let { item ->
        val image = art.image(item.image)
        var failed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val export = rememberFileWriter("png") { failed = true }
        ArtSheet(item.group.ifBlank { "插图" }, { selected = null }) {
            Picture(image, Modifier.fillMaxWidth().height(384.dp))
            if (item.detail.isNotEmpty()) Text(item.detail, style = NoteTextStyle)
            Text(item.prompt, style = SectionTextStyle)
            FlowRow {
                TextButton({ scope.launch {
                    val bytes = image.read()
                    if (bytes == null) failed = true else export("插图-${message.id}") { portraitPng(bytes, "") }
                } }) { Text("保存") }
                TextButton({
                    val wall = art.wallpaper(chat, true) ?: Wallpaper(null)
                    art.setWall(chat, wall.withPicture(image), role = true)
                    selected = null
                }) { Text("设为角色背景") }
                if (item.revision != message.contentRevision) TextButton({
                    art.update(item.copy(revision = message.contentRevision))
                    selected = null
                }) { Text("保留到当前回复") }
                if (tasks.enabled()) TextButton({ selected = null; redraw = item }) { Text("重绘") }
                TextButton({ art.delete(item); selected = null }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
            if (failed) Text("保存失败", color = MaterialTheme.colorScheme.error)
        }
    }
    redraw?.let { item ->
        ArtEditor(state, chat.role, if (item.error.isBlank()) "重绘插图" else "重试插图",
            art.refs(chat.role.id).selected(chat.role), message, item, close = { redraw = null })
    }
}
