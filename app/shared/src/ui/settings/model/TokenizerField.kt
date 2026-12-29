package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.FadeThrough
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.platform.getPlatform
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun TokenPrompt(model: ChatModel) {
    val resource = tokenResource(model.modelId, model.tokenizer) ?: return
    var show by remember(resource) { mutableStateOf(false) }
    LaunchedEffect(resource) { show = Tokenizers.firstUse(resource) }
    if (show) AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("下载分词资源？") },
        text = { Text("下载 ${resource.label}（${resource.sizeMiB} MiB）后可在本地计算 Token 用量。跳过后使用估算，可在设置的「分词资源」中下载。") },
        confirmButton = {
            TextButton({ show = false; Tokenizers.download(resource) }) { Text("下载") }
        },
        dismissButton = { TextButton({ show = false }) { Text("跳过") } }
    )
}

@Composable
internal fun TokenizerField(model: String, selected: String?, select: (String?) -> Unit) {
    if (!getPlatform().supportsTokenizer) return
    val resource = tokenResource(model, selected)
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("分词方案", Modifier.weight(1f))
        Box {
            TextButton({ expanded = true }) {
                val label = resource?.label ?: "基础估算"
                Text(if (selected == null) "自动（$label）" else label)
            }
            DropdownMenu(expanded, { expanded = false }) {
                DropdownMenuItem({ Text("自动匹配") }, { select(null); expanded = false })
                DropdownMenuItem({ Text("基础估算") }, { select("estimate"); expanded = false })
                for (item in TokenResource.entries) {
                    DropdownMenuItem({ Text(item.label) }, { select(item.id); expanded = false })
                }
            }
        }
    }
    if (resource != null) TokenResourceRow(resource, showName = false)
}

@Composable
internal fun TokenResourceSettings() {
    if (!getPlatform().supportsTokenizer) return
    var show by remember { mutableStateOf(false) }
    val resources = TokenResource.entries
    val ready = resources.count { Tokenizers.state(it) == ResourceState.Ready }
    SettingsLink("分词资源", "已下载 $ready/${resources.size}") { show = true }
    if (show) CardSheet("分词资源", { show = false }) {
        for (resource in resources) TokenResourceRow(resource, showName = true)
    }
}

@Composable
private fun TokenResourceRow(resource: TokenResource, showName: Boolean) {
    val state = Tokenizers.state(resource)
    var confirm by remember(resource) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = IconGap)) {
            if (showName) Text(resource.label, style = RowTextStyle)
            val size = "${resource.sizeMiB} MiB"
            val note = when {
                state == ResourceState.Failed -> "$size · 下载失败"
                !showName && state != ResourceState.Ready -> "$size · 暂用估算"
                else -> size
            }
            Text(note, style = NoteTextStyle)
        }
        ResourceAction(resource, state, Tokenizers.percent(resource), onDelete = { confirm = true })
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("删除 ${resource.label}？") },
        text = { Text("使用该资源的模型将暂时改用估算，重新下载后自动恢复。") },
        confirmButton = {
            TextButton({ confirm = false; Tokenizers.remove(resource) }) { Text("删除") }
        },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } }
    )
}

@Composable
internal fun ResourceAction(resource: TokenResource, state: ResourceState, percent: Int, onDelete: () -> Unit) {
    FadeThrough(state) { stage ->
        Box(Modifier.width(116.dp).heightIn(min = TouchTarget), contentAlignment = Alignment.CenterEnd) {
            when (stage) {
                ResourceState.Missing, ResourceState.Failed -> PrimaryButton(
                    { Tokenizers.download(resource) }, enabled = stage == state,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                ) { Text(if (stage == ResourceState.Failed) "重试" else "下载") }
                ResourceState.Downloading -> {
                    val fraction by animateFloatAsState(percent / 100f, motionTween(FeedbackMillis))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (percent == 100) "加载中…" else "$percent%", style = NoteTextStyle)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(6.dp),
                            gapSize = 0.dp, drawStopIndicator = {})
                    }
                }
                ResourceState.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(AppIcons.Check, size = 16, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("已下载", style = NoteTextStyle)
                    IconButton(onDelete, enabled = stage == state) {
                        Glyph(AppIcons.Delete, "删除${resource.label}", size = IconSizes.Medium, tint = Muted)
                    }
                }
            }
        }
    }
}
