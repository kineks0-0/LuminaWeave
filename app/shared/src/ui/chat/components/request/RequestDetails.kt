package io.github.kineks0_0.luminaweave.ui.chat.components.request

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.llm.RequestPart
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.ui.art.ArtSheet
import io.github.kineks0_0.luminaweave.ui.art.Picture
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.render.ChatHint
import io.github.kineks0_0.luminaweave.ui.render.HintRow
import io.github.kineks0_0.luminaweave.ui.softKeyboardVisible
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

@Composable
internal expect fun RequestDialog(close: () -> Unit, content: @Composable () -> Unit)

@Composable
internal fun RequestDetails(
    payload: String, trace: RequestTrace?, inMs: Boolean, availableHeight: State<Int>,
    replaying: Boolean? = null, toggleReplay: () -> Unit = {}
) {
    var expanded by remember(payload) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ expanded = !expanded }) {
            ChatHint { Text(if (expanded) "收起请求详情" else "请求详情", style = NoteTextStyle) }
        }
        if (replaying != null) TextButton({
            expanded = false
            toggleReplay()
        }) {
            HintRow {
                Glyph(if (replaying) AppIcons.Stop else AppIcons.Retry, size = IconSizes.Small, tint = LocalContentColor.current)
                Spacer(Modifier.width(Spacing.Xs.size))
                Text(if (replaying) "停止" else "回放", style = NoteTextStyle)
            }
        }
    }
    if (expanded) {
        // 聊天贴底时也要露出页签和收起按钮。
        val height = with(LocalDensity.current) { availableHeight.value.toDp() } - TouchTarget - GroupSpacing
        Surface(Modifier.heightIn(max = height.coerceAtLeast(TouchTarget * 4)),
            shape = RoundedCornerShape(PanelRadius), color = PageSurface) {
            Column(Modifier.padding(horizontal = Spacing.Xs.size)) { RequestContent(payload, trace, inMs) }
        }
    }
}

private enum class RequestTab(val title: String, val part: RequestPart?) {
    Overview("概览", null), Request("原始请求", RequestPart.Request),
    Reply("输出正文", RequestPart.Reply), Response("原始响应", RequestPart.Response)
}

@Suppress("DEPRECATION")
@Composable
internal fun RequestContent(payload: String, trace: RequestTrace?, inMs: Boolean, fullPage: Boolean = false) {
    val clipboard = LocalClipboardManager.current
    var full by remember(payload) { mutableStateOf(false) }
    var decision by remember(payload) { mutableStateOf(false) }
    val judge = trace?.uiDecision
    val selected = if (decision && judge != null) judge else trace
    var tab by remember(selected) {
        mutableStateOf(when {
            selected == null -> RequestTab.Overview
            selected.hasReply -> RequestTab.Reply
            else -> RequestTab.Response
        })
    }
    val part = tab.part
    val overview = if (decision && judge != null) judge.overview else payload
    val content = key(selected, tab) {
        when {
            part == null -> {
                val errors = selected?.renderErrors?.toMap().orEmpty()
                remember(overview, inMs, errors) {
                    val lines = requestOverview(Json.parseToJsonElement(overview).jsonObject, inMs, errors.values)
                    RequestDocument(lines.joinToString("\n"), lines.map { RequestLine(it) })
                }
            }
            part == RequestPart.Reply && selected?.hasReply != true -> null
            selected?.directory == null && selected?.text(part).orEmpty().length <= 8192 ->
                remember { requestDocument(selected?.text(part), part) }
            else -> produceState<RequestDocument?>(null) {
                value = withContext(Dispatchers.IO) { requestDocument(selected?.text(part), part) }
            }.value
        }
    }
    val search = remember(selected, tab) { ReadingSearch() }
    var formatted by remember(selected, tab) { mutableStateOf(true) }
    val scroll = key(selected, tab, formatted) { rememberLazyListState() }
    val folds = remember(content) { mutableStateMapOf<Int, Boolean>() }
    val display: @Composable () -> Unit = {
        val typing = search.open && softKeyboardVisible()
        if (!typing && judge != null) SegmentedTabs(if (decision) 1 else 0, 2f) {
            SegmentTab("主请求", !decision) { decision = false }
            SegmentTab("OpenUI 判断", decision) { decision = true }
        }
        if (!typing) SegmentedTabs(tab.ordinal, 4f) {
            RequestTab.entries.forEach { choice ->
                SegmentTab(choice.title, choice == tab) { tab = choice }
            }
        }
        if (selected == null && part == null) Text("原始数据已清除", style = NoteTextStyle)
        when {
            part == RequestPart.Reply && selected?.hasReply != true ->
                Text(if (selected == null) "原始数据已清除" else "未收到输出正文", style = NoteTextStyle)
            content == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                val pictures = when (part) {
                    RequestPart.Request -> selected?.inputs.orEmpty()
                    RequestPart.Response -> listOfNotNull(selected?.output)
                    else -> emptyList()
                }
                RequestBody(content, part, pictures, search, scroll, folds, formatted, { formatted = it },
                    expand = if (fullPage || full) null else ({ full = true }),
                    copy = { clipboard.setText(AnnotatedString(it)) })
            }
        }
    }
    if (full) {
        val close = { full = false }
        RequestDialog(close) {
            Surface(Modifier.fillMaxSize(), color = PageSurface) {
                Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize().padding(horizontal = ChatInset)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("请求详情", Modifier.weight(1f), style = SheetTitleStyle)
                            IconButton(close) { Glyph(AppIcons.ChevronDown, "收起全屏") }
                        }
                        display()
                    }
                }
            }
        }
    } else display()
}

@Composable
private fun RequestBody(
    content: RequestDocument, part: RequestPart?, pictures: List<LibraryImage>, search: ReadingSearch,
    scroll: LazyListState, folds: MutableMap<Int, Boolean>, formatted: Boolean, format: (Boolean) -> Unit,
    expand: (() -> Unit)?, copy: (String) -> Unit
) {
    val raw = content.raw
    if (raw.isNullOrEmpty()) {
        Text(if (raw == null) "原始数据已清除" else "未收到数据", Modifier.padding(vertical = RowPadding), style = NoteTextStyle)
        if (pictures.isNotEmpty()) RequestPictures(pictures)
        return
    }
    val lines = remember(content, formatted) { if (formatted) content.lines else plainLines(raw) }
    val query = search.query
    val hits = remember(lines, query) { if (query.isBlank()) emptyList() else findHits(lines.map { it.text }, query) }
    val hit = hits.getOrNull(search.index.coerceAtMost(hits.lastIndex))
    var copied by remember(content, query, formatted) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (content.format != null && !search.open) {
            TextButton({ format(true) }, contentPadding = PaddingValues(Spacing.Xs.size)) {
                Text(content.format, color = if (formatted) Ink else Muted, fontWeight = if (formatted) Title else null)
            }
            TextButton({ format(false) }, contentPadding = PaddingValues(Spacing.Xs.size)) {
                Text("原文", color = if (formatted) Muted else Ink, fontWeight = if (formatted) null else Title)
            }
        } else if (part == RequestPart.Reply) {
            val length = remember(raw) { raw.codePointCount(0, raw.length) }
            Text("$length 字", style = NoteTextStyle)
        }
        Spacer(Modifier.weight(1f))
        val label = when {
            copied -> "已复制"
            query.isNotBlank() -> "复制匹配行"
            part == RequestPart.Reply -> "复制正文"
            part == null -> "复制"
            else -> "复制原文"
        }
        TextButton({
            copy(content.copyText(query, formatted))
            copied = true
        }, enabled = query.isBlank() || hits.isNotEmpty(), contentPadding = PaddingValues(Spacing.Xs.size)) {
            Text(label, style = TypeScale.Caption)
        }
        IconButton({
            if (!search.open) expand?.invoke()
            search.toggle()
        }) {
            if (search.open) Glyph(AppIcons.Close, "关闭搜索", IconSizes.Medium)
            else Glyph(AppIcons.Search, "搜索当前内容", IconSizes.Medium)
        }
        if (expand != null) IconButton(expand) { Glyph(AppIcons.Expand, "全屏查看请求", IconSizes.Medium) }
    }
    if (search.open) search.Bar("查找内容", hits, autoFocus = expand == null)
    val visible by remember(lines) {
        derivedStateOf {
            val hidden = BooleanArray(lines.size)
            lines.indices.filter { index ->
                val parent = lines[index].parent
                hidden[index] = parent >= 0 && (hidden[parent] || !(folds[parent] ?: lines[parent].expanded))
                !hidden[index]
            }
        }
    }
    LaunchedEffect(hit, query, lines) {
        if (hit != null) {
            var parent = lines[hit.row].parent
            while (parent >= 0) {
                folds[parent] = true
                parent = lines[parent].parent
            }
        }
    }
    val target = hit?.let { visible.indexOf(it.row) } ?: -1
    LaunchedEffect(hit, query, target) {
        if (target >= 0) scroll.requestScrollToItem(target + if (pictures.isEmpty()) 0 else 1)
    }
    val size = if (expand == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = 360.dp)
    SelectionContainer {
        LazyColumn(size, state = scroll, contentPadding = PaddingValues(bottom = RowPadding)) {
            if (pictures.isNotEmpty()) item { RequestPictures(pictures) }
            items(visible, key = { it }) { index ->
                val line = lines[index]
                val active = hit?.takeIf { it.row == index }?.start
                if (part == null) {
                    val label = line.text.substringBefore('\t')
                    Row(Modifier.padding(vertical = Spacing.Xxs.size)) {
                        ReadingText(AnnotatedString(label), query, active?.takeIf { it < label.length },
                            NoteTextStyle, Modifier.width(104.dp))
                        ReadingText(AnnotatedString(line.text.substringAfter('\t')), query,
                            active?.takeIf { it > label.length }?.minus(label.length + 1), NoteTextStyle.copy(color = Ink))
                    }
                } else {
                    val open = folds[index] ?: (line.expanded && line.decoded == null)
                    RequestLineView(line, part == RequestPart.Reply, open, query, active) { folds[index] = !open }
                }
            }
        }
    }
}

@Composable
private fun RequestLineView(
    line: RequestLine, reply: Boolean, open: Boolean, query: String, active: Int?, toggle: () -> Unit
) {
    val code = NoteTextStyle.copy(color = Ink, fontFamily = FontFamily.Monospace)
    val child = line.depth > 0
    val indent = Spacing.Md.size * line.depth.coerceAtMost(5)
    val text = buildAnnotatedString {
        append(line.text)
        if (line.keyLength > 0) addStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = Title),
            0, line.keyLength - 2)
        line.value?.let {
            addStyle(SpanStyle(color = if (it.isString) AdditionInk else WarningInk), line.keyLength, length)
        }
        if (line.summary != null && (!open || line.event != null)) {
            withStyle(SpanStyle(color = Muted)) { append(if (line.event != null) " " else ""); append(line.summary) }
        }
    }
    if (line.summary != null) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "折叠" else "展开", onClick = toggle)
            .heightIn(min = TouchTarget).padding(start = indent), verticalAlignment = Alignment.CenterVertically) {
            DisclosureArrow(open)
            line.event?.let { Text("$it", Modifier.padding(horizontal = Spacing.Sm.size), style = NoteTextStyle) }
            ReadingText(text, query, active, code, maxLines = 2)
        }
    } else {
        val inset = if (child) indent + Spacing.Xl.size else indent
        Column(Modifier.padding(start = inset)) {
            val clipped = line.decoded != null && active == null
            ReadingText(text, query, active, if (reply) ReadingTextStyle else code, maxLines = if (clipped) 3 else Int.MAX_VALUE)
            if (line.decoded != null) {
                TextButton(toggle) { Text(if (open) "收起正文" else "展开正文") }
                if (open) ReadingText(AnnotatedString(line.decoded), query, null, ReadingTextStyle)
            }
        }
    }
}

@Composable
private fun RequestPictures(pictures: List<LibraryImage>) {
    var selected by remember { mutableStateOf<LibraryImage?>(null) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
        itemsIndexed(pictures) { index, image ->
            Picture(image, Modifier.size(ItemHeight * 2).clip(RoundedCornerShape(PanelRadius))
                .clickable(onClickLabel = "预览图片 ${index + 1}") { selected = image }, fill = true)
        }
    }
    selected?.let { image ->
        ArtSheet("图片预览", { selected = null }) {
            Picture(image, Modifier.fillMaxWidth().aspectRatio(1f))
        }
    }
}

internal fun requestDuration(ms: Long, inMs: Boolean) =
    if (inMs) "$ms ms" else (ms / 1000.0).toString().removeSuffix(".0") + " s"

internal fun requestOverview(data: JsonObject, inMs: Boolean, renderErrors: Collection<String> = emptyList()) = buildList {
    fun duration(label: String, key: String) {
        val ms = data[key]?.jsonPrimitive?.longOrNull
        val text = if (ms == null) "未测得" else requestDuration(ms, inMs)
        add("$label\t$text")
    }
    fun field(label: String, key: String, fallback: String? = null, unit: String = "") {
        val value = data[key]?.jsonPrimitive?.content?.plus(unit) ?: fallback ?: return
        add("$label\t$value")
    }
    field("协议", "protocol")
    field("接口", "endpoint")
    field("HTTP 状态", "status")
    field("错误", "error")
    field("请求模型", "requestModel")
    field("聊天辅助", "chatAgent")
    field("OpenUI 判断", "uiDecision")
    field("提示词注入", "uiIncluded")
    for (error in renderErrors) add("OpenUI 渲染\t$error")
    val streaming = "endpoint" !in data || "firstTextMs" in data || "fields" in data
    field("返回模型", "model", if (streaming) "未返回" else null)
    field("请求强度", "requestEffort", if (streaming) "未指定" else null)
    field("返回强度", "effort", if (streaming) "未返回" else null)
    if (streaming) {
        field("思考字段", "fields", "未返回")
        duration("思考时长", "thinkingMs")
        duration("正文首字", "firstTextMs")
    }
    duration("总耗时", "totalMs")
    field("平均速度", "tokensPerSecond", unit = " Token/s")
    field("输入 Token", "input")
    field("输出 Token", "output")
    field("思考 Token", "reasoningTokens")
    val cached = data["cached"]?.jsonPrimitive?.longOrNull
    val input = data["input"]?.jsonPrimitive?.longOrNull
    val missed = data["cacheMiss"]?.jsonPrimitive?.longOrNull
        ?: if (input != null && cached != null && cached in 0..input) input - cached else null
    val rate = if (cached != null && missed != null && cached + missed > 0) {
        val percent = (cached * 1000.0 / (cached + missed)).roundToInt() / 10.0
        percent.toString().removeSuffix(".0") + "%"
    } else "未知"
    if (streaming || input != null || cached != null) add("缓存命中率\t$rate")
    field("缓存读取", "cached", unit = " Token")
    if (missed != null) add("缓存未命中\t$missed Token")
    field("缓存写入", "cacheWrite", unit = " Token")
    field("结束原因", "finish")
}
