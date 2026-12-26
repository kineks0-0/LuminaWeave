package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.chat.components.ReadingSearch
import io.github.kineks0_0.luminaweave.ui.chat.components.findHits
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.softKeyboardVisible
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class PreviewView(val title: String) {
    Messages("提示词预览"), ModelInput("模型输入"), Sources("来源目录"), Debug("片段调试")
}

@Composable
internal fun PromptPreview(state: AppState, full: Boolean, setFull: (Boolean) -> Unit, close: () -> Unit) {
    val chat = state.current
    val initialTarget = remember(chat) { state.previewSource ?: -1 }
    LaunchedEffect(chat) { state.previewSource = null }
    val developer = state.developerMode
    var history by remember(chat) { mutableStateOf(false) }
    var showDetails by remember(chat) { mutableStateOf(false) }
    var view by remember(chat, developer) { mutableStateOf(PreviewView.Messages) }
    var collect by remember(chat, developer) { mutableStateOf(false) }
    val draft by remember(chat, collect) {
        derivedStateOf { if (collect) chat.draftPlan.compose(debug = true) else chat.preview }
    }
    val last = chat.lastRequest
    val result = if (history) PromptResult(last?.parts.orEmpty(), emptyList()) else draft
    val parts = result.parts
    val fragments = remember(parts) { parts.fragments() }
    val debugScroll = key(chat, developer) { rememberLazyListState() }
    var expandedTrace by remember(chat, developer, result) { mutableIntStateOf(-1) }
    var target by remember(chat, history) { mutableIntStateOf(if (history) -1 else initialTarget) }
    val model = chat.memory.chatModel
    val unit = chat.library.tokenUnit
    val branch = chat.active.id
    val endpoint = model?.let { chat.library.services[it.serviceId]?.endpoint }
    val scope = if (model != null && endpoint != null) RequestScope(branch, chat.preset.id, endpoint, model) else null
    val previous = last?.takeUnless { history }
    val comparable = previous?.scope?.branch == branch
    val review = key(parts, previous, branch, scope, model, unit, Tokenizers.revision) {
        produceState<PromptReview?>(null) {
            value = withContext(Dispatchers.Default) { reviewPrompt(parts, model, unit, previous, branch, scope) }
        }
    }.value
    val pages = remember(review) {
        buildList {
            review?.let {
                add(ReviewPage("发送顺序", it.order))
                add(ReviewPage("来源占用", it.sources))
                it.changes?.let { changes -> add(ReviewPage("变化 ${changes.size}", changes, diff = true)) }
            }
        }
    }
    val pager = key(chat, history, comparable) { rememberTabPagerState(if (comparable) 3 else 2) }
    val search = remember(chat, history) { ReadingSearch() }
    LaunchedEffect(view, target, pages) {
        if (view == PreviewView.Messages && target in fragments.indices && pages.isNotEmpty()) {
            if (search.open) search.toggle()
            pager.pager.requestScrollToPage(0)
            pages.first().locate(fragments[target])
            target = -1
        }
    }
    if (full) {
        NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true) {
            when {
                view != PreviewView.Messages -> view = PreviewView.Messages
                search.open -> search.toggle()
                else -> setFull(false)
            }
        }
    }
    Column(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = ChatInset), verticalAlignment = Alignment.CenterVertically) {
            if (view != PreviewView.Messages) {
                IconButton({ view = PreviewView.Messages }) { Glyph(AppIcons.ChevronLeft, "返回预览") }
            }
            val title = if (view == PreviewView.ModelInput && history) "上次请求 · 模型输入" else view.title
            Text(title, Modifier.weight(1f), style = SheetTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (view == PreviewView.Messages) {
                if (parts.isNotEmpty()) IconButton(search::toggle) {
                    if (search.open) Glyph(AppIcons.Close, "关闭搜索") else Glyph(AppIcons.Search, "搜索来源和正文")
                }
                if (parts.isNotEmpty() || (!history && developer)) Box {
                    var menu by remember { mutableStateOf(false) }
                    MoreButton("预览选项") { menu = true }
                    PopupMenu(menu, { menu = false }, overIcon = true) {
                        if (parts.isNotEmpty()) {
                            ActionItem("模型输入", AppIcons.Document) { view = PreviewView.ModelInput }
                            ActionItem("来源目录", AppIcons.List) { view = PreviewView.Sources }
                        }
                        if (!history && developer) ActionItem("片段调试", AppIcons.Sliders) {
                            collect = true
                            view = PreviewView.Debug
                        }
                    }
                }
            }
            IconButton({ setFull(!full) }, Modifier.semantics {
                contentDescription = if (full) "收起全屏" else "展开全屏"
            }) {
                FadeThrough(full) { expanded -> Glyph(if (expanded) AppIcons.ChevronDown else AppIcons.Expand) }
            }
        }
        val inset = Modifier.padding(horizontal = ChatInset)
        when (view) {
            PreviewView.Messages -> {
                val typing = search.open && softKeyboardVisible()
                if (!typing) SegmentedTabs(if (history) 1 else 0, 2f, inset.padding(vertical = Spacing.Sm.size)) {
                    SegmentTab("发送前预览", !history, large = true) { history = false }
                    SegmentTab("上次请求", history, large = true) { history = true }
                }
                if (history && last != null && last.scope?.branch != branch) {
                    Text(if (last.scope == null) "分支未知" else "来自其他分支", inset, style = NoteTextStyle)
                }
                val data = review
                when {
                    parts.isEmpty() && !comparable -> Text(if (history) "尚未发送请求" else "暂无预览内容", inset, color = Muted)
                    data == null -> LinearProgressIndicator(inset.fillMaxWidth())
                    else -> {
                        val page = pages[pager.currentPage]
                        val hits = remember(page, search.query) { findHits(page.lines, search.query) }
                        if (search.open) {
                            search.Bar("搜索来源或正文", hits, inset)
                        } else Column(inset) {
                            val optional = if (!history && model != null) chat.optionalUIInstruction else null
                            val hasDetails = data.prefix != null || optional != null
                            ContextSummary(data, history, model, unit, showDetails.takeIf { hasDetails }) {
                                showDetails = !showDetails
                            }
                            val extra = if (optional != null && model != null) key(optional, model, Tokenizers.revision) {
                                produceState<Int?>(null, showDetails) {
                                    if (showDetails && value == null) value = withContext(Dispatchers.Default) {
                                        listOf(PromptPart("system", optional)).inputBudget(model).counts.single()
                                    }
                                }.value
                            } else null
                            if (hasDetails) Expandable(showDetails) {
                                CacheDetails(data, unit, fragments) { target = it }
                                if (optional != null) Text("OpenUI 按需 ${extra?.let(unit::signed) ?: "…"}", style = NoteTextStyle)
                            }
                        }
                        UnderlineTabs(pages.map { it.title }, pager, edgePadding = ChatInset, fixed = true)
                        TabPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
                            val item = pages[index]
                            val hit = if (item === page) hits.getOrNull(search.index.coerceAtMost(hits.lastIndex)) else null
                            key(item) { item.Content(data.budget.total, unit, search.query, hit) }
                        }
                    }
                }
                if (!typing && initialTarget >= 0) TextButton(close, Modifier.fillMaxWidth()) { Text("返回修改") }
            }
            PreviewView.ModelInput -> {
                val protocol = if (history) ServiceProtocol.forEndpoint(last?.scope?.endpoint)
                    else model?.let { chat.library.services[it.serviceId]?.protocol }
                ModelInput(parts, inset.weight(1f), protocol)
            }
            PreviewView.Sources -> LazyColumn(inset.weight(1f)) {
                itemsIndexed(fragments) { index, fragment ->
                    Row(Modifier.fillMaxWidth().clickable {
                        target = index
                        view = PreviewView.Messages
                    }.padding(vertical = RowPadding)) {
                        PromptSourceMark(fragment.source, top = Spacing.Xs.size)
                        Column {
                            Text(fragment.source, fontWeight = Title)
                            Text(fragment.text, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            PreviewView.Debug -> TraceList(result, fragments, inset.weight(1f), debugScroll,
                expandedTrace, { expandedTrace = it }) { index ->
                target = index
                view = PreviewView.Messages
            }
        }
    }
}

@Composable
private fun ContextSummary(
    review: PromptReview, history: Boolean, model: ChatModel?, unit: TokenUnit,
    expanded: Boolean?, toggle: () -> Unit
) {
    val budget = review.budget
    val total = unit.format(budget.total)
    val limit = model?.inputLimit
    val label = if (history) "重新估算" else "预计输入"
    val numbers = if (limit == null || history) total else "${total.removeSuffix(" Token")} / ${unit.format(limit)}"
    val amount = "${numbers.removeSuffix(" Token")} Token"
    val click = if (expanded == null) Modifier else Modifier
        .clickable(onClickLabel = if (expanded) "收起用量详情" else "展开用量详情", onClick = toggle)
        .heightIn(min = TouchTarget)
    Column(Modifier.fillMaxWidth().then(click), verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f).padding(vertical = Spacing.Xs.size),
                horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("$label $amount", style = TypeScale.Label, fontWeight = Title)
                review.delta?.let { Text("较上次 ${unit.signed(it).removeSuffix(" Token")}", style = NoteTextStyle) }
            }
            if (expanded != null) DisclosureArrow(expanded, vertical = true)
        }
        Row(Modifier.fillMaxWidth().height(Spacing.Sm.size).clip(CircleShape)) {
            for (group in review.sources) {
                Spacer(Modifier.weight(group.tokens.toFloat()).fillMaxHeight().background(promptSourceColor(group.source)))
            }
        }
    }
    if (limit != null && !history && budget.total > limit) {
        Text("超出 ${unit.format(budget.total - limit)}", color = RemovalInk, style = NoteTextStyle)
    }
    budget.encoding?.let { Text(it, style = NoteTextStyle) }
}

@Composable
private fun CacheDetails(
    review: PromptReview, unit: TokenUnit, fragments: List<PromptFragment>, locate: (Int) -> Unit
) {
    val prefix = review.prefix ?: return
    val percent = (review.reusable * 100.0 / review.budget.total).roundToInt()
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
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
            Text("预计可复用 ${unit.format(review.reusable)} / $percent%", style = NoteTextStyle)
            Text(change, maxLines = 1, overflow = TextOverflow.Ellipsis, style = NoteTextStyle)
        }
        if (target >= 0) Glyph(AppIcons.ChevronRight, size = IconSizes.Compact)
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
