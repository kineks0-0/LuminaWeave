package io.github.kineks0_0.luminaweave.ui.chat.panels

import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.llm.estimateTokens
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptFragment
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPrefix
import io.github.kineks0_0.luminaweave.domain.prompt.PromptResult
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.commonPrefix
import io.github.kineks0_0.luminaweave.domain.prompt.fragments
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.Expandable
import io.github.kineks0_0.luminaweave.ui.components.ModelInput
import io.github.kineks0_0.luminaweave.ui.components.PromptSourceMark
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class PreviewView(val title: String) {
    Messages("提示词预览"), ModelInput("模型输入"), Sources("来源目录"), Debug("片段调试")
}

@Composable
internal fun promptPreviewContent(state: AppState, close: () -> Unit): (@Composable () -> Unit)? {
    val chat = state.current
    val initialTarget = remember(chat) { state.previewSource ?: -1 }
    LaunchedEffect(chat) { state.previewSource = null }
    val developer = state.developerMode
    var full by remember { mutableStateOf(false) }
    var history by remember(chat) { mutableStateOf(false) }
    var sources by remember { mutableStateOf(initialTarget >= 0) }
    var view by remember(chat, developer) { mutableStateOf(PreviewView.Messages) }
    // 跟随本次预览的生命周期。切换会话、关闭开发者模式或离开预览时释放跟踪信息。
    var collect by remember(chat, developer) { mutableStateOf(false) }
    val draft by remember(chat, collect) {
        derivedStateOf { if (collect) chat.draftPlan.compose(debug = true) else chat.preview }
    }
    val result = if (history) PromptResult(chat.lastRequest?.parts.orEmpty(), emptyList()) else draft
    val parts = result.parts
    val fragments = remember(parts) { parts.fragments() }
    val scroll = key(history) { rememberLazyListState() }
    val debugScroll = key(chat, developer) { rememberLazyListState() }
    var expandedTrace by remember(chat, developer, result) { mutableIntStateOf(-1) }
    var target by remember(chat, history) { mutableIntStateOf(if (history) -1 else initialTarget) }
    val config = chat.memory.chatModel
    val content: @Composable ColumnScope.() -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (view == PreviewView.Messages) {
                SegmentedTabs(if (history) 1 else 0, 2f, Modifier.weight(1f)) {
                    SegmentTab("发送前预览", !history, large = true) { history = false }
                    SegmentTab("上次请求", history, large = true) { history = true }
                }
            } else {
                IconButton({ view = PreviewView.Messages }) { Glyph(AppIcons.ChevronLeft, "返回预览") }
                val title = if (view == PreviewView.ModelInput && history) "上次请求 · 模型输入" else view.title
                Text(title, Modifier.weight(1f),
                    style = LocalTextStyle.current.merge(SheetTitleStyle))
            }
            IconButton({ full = !full }) {
                if (full) Glyph(AppIcons.ChevronDown, "收起全屏", 22)
                else Glyph(AppIcons.Expand, "展开全屏", 21)
            }
        }
        when (view) {
            PreviewView.Messages -> {
                FlowRow(Modifier.fillMaxWidth().heightIn(min = 46.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                    val status = when {
                        !history -> "未发送"
                        chat.lastRequest != null -> "已发送"
                        else -> "尚未发送请求"
                    }
                    Text(status, style = SectionTextStyle)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val padding = PaddingValues(horizontal = 5.dp)
                        if (!history && developer) TextButton({ collect = true; view = PreviewView.Debug },
                            Modifier.widthIn(min = 48.dp), contentPadding = padding) { Text("调试") }
                        if (parts.isNotEmpty()) {
                            TextButton({ view = PreviewView.ModelInput }, contentPadding = padding) { Text("模型输入") }
                            TextButton({ sources = !sources; target = -1 }, contentPadding = padding) {
                                Text(if (sources) "隐藏来源" else "显示来源")
                            }
                            if (sources) IconButton({ view = PreviewView.Sources }) {
                                Glyph(AppIcons.List, "来源目录", 21)
                            }
                        }
                    }
                }
                if (!history && config != null) {
                    val endpoint = chat.library.services[config.serviceId]?.endpoint
                    val previous = chat.lastRequest?.takeIf {
                        endpoint != null && it.scope == RequestScope(chat.active.id, chat.preset.id, endpoint, config)
                    }?.parts
                    val usage by produceState<ContextUsage?>(null, config, parts, previous, Tokenizers.revision) {
                        value = null
                        value = withContext(Dispatchers.Default) {
                            val input = countInput(config, parts)
                            val prefix = previous?.let { parts.commonPrefix(it) }
                            ContextUsage(input.total, input.encoding, prefix, prefix?.estimateTokens(config) ?: 0)
                        }
                    }
                    val optional = chat.optionalUIInstruction
                    val extra by produceState<Int?>(null, optional, config, Tokenizers.revision) {
                        value = optional?.let { text ->
                            withContext(Dispatchers.Default) {
                                countInput(config, listOf(PromptPart("system", text))).total - countInput(config, emptyList()).total
                            }
                        }
                    }
                    usage?.let { context ->
                        val unit = chat.library.tokenUnit
                        ContextSummary(context, unit, fragments, sources) { index ->
                            sources = true
                            target = index
                            scroll.requestScrollToItem(index)
                        }
                        extra?.let { Text("OpenUI 按需 +${unit.compact(it)}", style = NoteTextStyle) }
                        if (sources || context.total > config.inputLimit) {
                            Text("${context.encoding ?: "估算"} · 上限 ${unit.format(config.inputLimit)}", style = NoteTextStyle)
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                if (!history && parts.isEmpty()) Text("暂无预览内容", color = Muted)
                LaunchedEffect(target, view) {
                    if (target in fragments.indices) scroll.scrollToItem(target)
                }
                LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(bottom = 22.dp)) {
                    itemsIndexed(fragments) { index, fragment ->
                        val part = parts[fragment.position]
                        val header = part.role != "system" || index == 0 || parts[fragments[index - 1].position].role != "system"
                        MessageBody(part, fragment, header, sources, target == index)
                    }
                }
                if (initialTarget >= 0) TextButton({
                    full = false
                    close()
                }, Modifier.fillMaxWidth()) { Text("返回修改") }
            }
            PreviewView.ModelInput -> {
                val protocol = if (history) ServiceProtocol.forEndpoint(chat.lastRequest?.scope?.endpoint)
                    else config?.let { chat.library.services[it.serviceId]?.protocol }
                ModelInput(parts, Modifier.weight(1f), protocol)
            }
            PreviewView.Sources -> LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(fragments) { index, fragment ->
                    Row(Modifier.fillMaxWidth().clickable {
                        target = index
                        view = PreviewView.Messages
                    }.padding(vertical = 14.dp)) {
                        PromptSourceMark(fragment.source, top = 4.dp)
                        Column {
                            Text(fragment.source, fontWeight = Title)
                            Text(fragment.text, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            PreviewView.Debug -> TraceList(result, fragments, Modifier.weight(1f), debugScroll,
                expandedTrace, { expandedTrace = it }) { index ->
                target = index
                sources = true
                view = PreviewView.Messages
            }
        }
    }
    if (full) {
        NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) {
            if (view == PreviewView.Messages) full = false else view = PreviewView.Messages
        }
        Surface(Modifier.fillMaxSize(), color = PageSurface) {
            Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize().padding(horizontal = ChatInset, vertical = 10.dp), content = content)
            }
        }
        return null
    }
    return {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.84f).padding(horizontal = ChatInset), content = content)
    }
}

private data class ContextUsage(val total: Int, val encoding: String?, val prefix: PromptPrefix?, val reusable: Int)

private fun TokenUnit.compact(tokens: Int): String {
    if (tokens < size) return format(tokens)
    val step = size / 10
    return format((tokens.toDouble() / step).roundToInt() * step)
}

@Composable
private fun ContextSummary(
    usage: ContextUsage, unit: TokenUnit, fragments: List<PromptFragment>, sources: Boolean, locate: (Int) -> Unit
) {
    val total = "总上下文 ${unit.compact(usage.total)}"
    val prefix = usage.prefix
    if (prefix == null) {
        Text(total, style = NoteTextStyle)
        return
    }
    val percent = (usage.reusable * 100.0 / usage.total).roundToInt()
    val before = prefix.previousSource
    val after = prefix.currentSource
    val change = when {
        before == null && after == null -> "与上次一致"
        before == null -> "新增 · $after"
        after == null -> "已移除 · $before"
        before == after -> "首个变化 · $after"
        else -> "首个变化 · $before → $after"
    }
    val target = fragments.indexOfFirst { it.position == prefix.position && it.source == after }
        .takeIf { it >= 0 } ?: fragments.indexOfFirst { it.position == prefix.position }
    val click = if (target >= 0) Modifier.clickable(onClickLabel = "定位首个变化") { locate(target) } else Modifier
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(total, style = NoteTextStyle)
            Text("预计可复用 ${unit.compact(usage.reusable)} / $percent%", style = NoteTextStyle)
            if (sources) Text(change, maxLines = 1, overflow = TextOverflow.Ellipsis, style = NoteTextStyle)
        }
        if (target >= 0) Glyph(AppIcons.ChevronRight, size = IconSizes.Compact)
    }
}

@Composable
private fun MessageBody(part: PromptPart, fragment: PromptFragment, header: Boolean, sources: Boolean, highlight: Boolean) {
    if (header) {
        HorizontalDivider(Modifier.padding(top = 6.dp, bottom = 12.dp))
        Text(part.label, style = LocalTextStyle.current.merge(SheetTitleStyle))
    }
    Row(Modifier.fillMaxWidth().background(if (highlight) Quiet else Color.Transparent).padding(vertical = 8.dp)) {
        PromptSourceMark(fragment.source, top = if (sources) 4.dp else 5.dp)
        Column {
            if (sources) Text(fragment.source, color = Muted, fontSize = NoteTextStyle.fontSize)
            val text = if (part.origins.isEmpty()) fragment.text else fragment.text.removeSuffix("\n")
            Text(text, style = LocalTextStyle.current.merge(ReadingTextStyle))
        }
    }
}

@Composable
private fun TraceList(
    result: PromptResult, fragments: List<PromptFragment>, modifier: Modifier,
    scroll: androidx.compose.foundation.lazy.LazyListState, open: Int, expand: (Int) -> Unit, locate: (Int) -> Unit
) {
    LazyColumn(modifier, state = scroll, contentPadding = PaddingValues(bottom = GroupSpacing)) {
        itemsIndexed(result.traces) { index, trace ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { expand(if (open == index) -1 else index) }.padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                PromptSourceMark(trace.source, top = 4.dp, modifier = Modifier.align(Alignment.Top))
                Column(Modifier.weight(1f)) {
                    Text(trace.source, fontWeight = Title)
                    if (trace.source != trace.reason) Text(trace.reason, color = Muted, fontSize = NoteTextStyle.fontSize)
                }
                DisclosureArrow(open == index)
            }
            Expandable(open == index) {
                val target = fragments.indexOfFirst { it.position == trace.position && it.source == trace.source }
                val output = fragments.getOrNull(target)?.text?.removeSuffix("\n")
                if (trace.input.isNotBlank() && trace.input != output) {
                    Text("输入", color = Muted, fontSize = NoteTextStyle.fontSize)
                    Text(trace.input, Modifier.padding(bottom = 10.dp), lineHeight = SummaryTextStyle.lineHeight)
                }
                if (trace.position != null && output != null) {
                    Text(if (trace.input == output) "输入与输出" else "输出", color = Muted, fontSize = NoteTextStyle.fontSize)
                    Text(output, lineHeight = SummaryTextStyle.lineHeight)
                    val message = result.parts[trace.position]
                    TextButton({ locate(target) }) { Text("定位到第 ${trace.position + 1} 条 · ${message.label}") }
                }
            }
        }
    }
}
