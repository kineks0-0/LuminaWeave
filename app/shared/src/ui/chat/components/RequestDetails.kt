package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.llm.RequestPart
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.ui.art.ArtSheet
import io.github.kineks0_0.luminaweave.ui.art.Picture
import io.github.kineks0_0.luminaweave.ui.components.SearchRow
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

private val prettyJson = Json { prettyPrint = true }

@Composable
internal fun RequestDetails(payload: String, trace: RequestTrace?, inMs: Boolean) {
    var expanded by remember(payload) { mutableStateOf(false) }
    TextButton({ expanded = !expanded }) {
        ChatHint { Text(if (expanded) "收起请求详情" else "请求详情", style = NoteTextStyle) }
    }
    if (expanded) RequestContent(payload, trace, inMs)
}

private class RequestText(val raw: String?, val lines: List<String>)

private fun readText(trace: RequestTrace?, part: RequestPart): RequestText {
    val raw = trace?.text(part) ?: return RequestText(null, emptyList())
    val display = if (part == RequestPart.Request && raw.startsWith('{')) {
        runCatching { prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(raw)) }.getOrDefault(raw)
    } else raw
    return RequestText(raw, display.lines())
}

@Composable
internal fun RequestContent(payload: String, trace: RequestTrace?, inMs: Boolean, fullPage: Boolean = false) {
    var decision by remember(payload) { mutableStateOf(false) }
    val judge = trace?.uiDecision
    if (judge != null) {
        SegmentedTabs(if (decision) 1 else 0, 2f) {
            SegmentTab("主请求", !decision) { decision = false }
            SegmentTab("OpenUI 判断", decision) { decision = true }
        }
    }
    val selected = if (decision && judge != null) judge else trace
    var tab by remember(selected) { mutableIntStateOf(0) }
    SegmentedTabs(tab, 3f) {
        SegmentTab("概览", tab == 0) { tab = 0 }
        SegmentTab("请求", tab == 1) { tab = 1 }
        SegmentTab("响应", tab == 2) { tab = 2 }
    }
    var responseTab by remember(tab) { mutableIntStateOf(0) }
    val hasReply = selected?.hasReply == true
    if (tab == 2 && hasReply) {
        SegmentedTabs(responseTab, 2f) {
            SegmentTab("最终回复", responseTab == 0) { responseTab = 0 }
            SegmentTab("原始响应", responseTab == 1) { responseTab = 1 }
        }
    }
    key(selected, tab, responseTab) {
        val part = when {
            tab == 0 -> null
            tab == 1 -> RequestPart.Request
            hasReply && responseTab == 0 -> RequestPart.Reply
            else -> RequestPart.Response
        }
        val content = when {
            part == null -> remember(payload, inMs) {
                val overview = if (decision && judge != null) judge.overview else payload
                RequestText(overview, requestOverview(Json.parseToJsonElement(overview).jsonObject, inMs))
            }
            selected?.directory == null -> remember { readText(selected, part) }
            else -> produceState<RequestText?>(null) {
                value = withContext(Dispatchers.IO) { readText(selected, part) }
            }.value
        }
        RequestBody(content, part, selected, inMs, fullPage)
    }
}

@Suppress("DEPRECATION")
@Composable
private fun RequestBody(
    content: RequestText?, part: RequestPart?, selected: RequestTrace?, inMs: Boolean, fullPage: Boolean
) {
    val raw = content?.raw
    if (content == null) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (raw.isNullOrEmpty()) {
        ChatHint { Text(if (raw == null) "原始数据已清除" else "未收到数据", style = NoteTextStyle) }
    } else {
        val lines = content.lines
        var query by remember { mutableStateOf("") }
        val matches = remember(lines, query) {
            if (query.isBlank()) lines else lines.filter { it.contains(query, ignoreCase = true) }
        }
        val clipboard = LocalClipboardManager.current
        var copied by remember(query, inMs) { mutableStateOf(false) }
        SearchRow("搜索", query, { query = it }) {
            TextButton({
                val text = if (part == null || query.isNotBlank()) matches.joinToString("\n") else raw
                clipboard.setText(AnnotatedString(text))
                copied = true
            }, enabled = matches.isNotEmpty()) {
                ChatHint { Text(if (copied) "已复制" else if (query.isBlank()) "复制" else "复制匹配行") }
            }
        }
        if (matches.isEmpty()) ChatHint { Text("没有匹配内容", style = NoteTextStyle) }
        else key(query) {
            val pictures = when (part) {
                RequestPart.Request -> selected?.inputs.orEmpty()
                RequestPart.Response -> listOfNotNull(selected?.output)
                else -> emptyList()
            }
            ChatHint(block = true) { RequestLines(matches, part == null, fullPage, pictures) }
        }
    }
}

@Composable
private fun RequestLines(matches: List<String>, overview: Boolean, fullPage: Boolean, pictures: List<LibraryImage>) {
    val rows = remember(matches) {
        if (overview || matches.none { it.length > 2048 }) matches
        else matches.flatMap { if (it.isEmpty()) listOf("") else it.chunked(2048) }
    }
    val size = if (fullPage) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = 360.dp)
    LazyColumn(size, verticalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
        if (pictures.isNotEmpty()) item { RequestPictures(pictures) }
        items(rows) { line ->
            SelectionContainer {
                if (overview) Row {
                    Text(line.substringBefore('\t'), Modifier.width(104.dp), style = NoteTextStyle, color = Muted)
                    Text(line.substringAfter('\t'), style = NoteTextStyle, color = Ink)
                } else Text(line, style = NoteTextStyle, fontFamily = FontFamily.Monospace, color = Ink)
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

internal fun requestOverview(data: JsonObject, inMs: Boolean) = buildList {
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
