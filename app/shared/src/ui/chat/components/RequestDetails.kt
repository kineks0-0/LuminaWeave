package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.ui.components.SearchRow
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

private val prettyJson = Json { prettyPrint = true }

@Suppress("DEPRECATION")
@Composable
internal fun RequestDetails(payload: String, trace: RequestTrace?, inMs: Boolean) {
    var expanded by remember(payload) { mutableStateOf(false) }
    TextButton({ expanded = !expanded }) {
        ChatHint { Text(if (expanded) "收起请求详情" else "请求详情", style = NoteTextStyle) }
    }
    if (!expanded) return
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
    val hasReply = !selected?.reply.isNullOrEmpty()
    if (tab == 2 && hasReply) {
        SegmentedTabs(responseTab, 2f) {
            SegmentTab("最终回复", responseTab == 0) { responseTab = 0 }
            SegmentTab("原始响应", responseTab == 1) { responseTab = 1 }
        }
    }
    val raw = when (tab) {
        0 -> if (decision && judge != null) judge.overview else payload
        1 -> selected?.request
        else -> if (hasReply && responseTab == 0) selected.reply else selected?.response
    }
    if (raw.isNullOrEmpty()) {
        ChatHint { Text(if (trace == null) "原始数据已清除" else "未收到数据", style = NoteTextStyle) }
        return
    }
    key(tab, responseTab) {
        val lines = remember(raw, inMs) {
            when (tab) {
                0 -> requestOverview(Json.parseToJsonElement(raw).jsonObject, inMs)
                1 -> runCatching { prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(raw)) }
                    .getOrDefault(raw).lines()
                else -> raw.lines()
            }
        }
        var query by remember { mutableStateOf("") }
        val matches = remember(lines, query) {
            if (query.isBlank()) lines else lines.filter { it.contains(query, ignoreCase = true) }
        }
        val clipboard = LocalClipboardManager.current
        var copied by remember(query, inMs) { mutableStateOf(false) }
        SearchRow("搜索", query, { query = it }) {
            TextButton({
                val text = if (tab == 0 || query.isNotBlank()) matches.joinToString("\n") else raw
                clipboard.setText(AnnotatedString(text))
                copied = true
            }, enabled = matches.isNotEmpty()) {
                ChatHint { Text(if (copied) "已复制" else if (query.isBlank()) "复制" else "复制匹配行") }
            }
        }
        if (matches.isEmpty()) ChatHint { Text("没有匹配内容", style = NoteTextStyle) }
        else key(query) {
            ChatHint(block = true) { RequestLines(matches, tab == 0) }
        }
    }
}

@Composable
private fun RequestLines(matches: List<String>, overview: Boolean) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        items(matches) { line ->
            SelectionContainer {
                if (overview) Row {
                    Text(line.substringBefore('\t'), Modifier.width(104.dp), style = NoteTextStyle, color = Muted)
                    Text(line.substringAfter('\t'), style = NoteTextStyle, color = Ink)
                } else Text(line, style = NoteTextStyle, fontFamily = FontFamily.Monospace, color = Ink)
            }
        }
    }
}

internal fun requestOverview(data: JsonObject, inMs: Boolean) = buildList {
    fun duration(label: String, key: String) {
        val ms = data[key]?.jsonPrimitive?.longOrNull
        val text = when {
            ms == null -> "未测得"
            inMs -> "$ms ms"
            else -> (ms / 1000.0).toString().removeSuffix(".0") + " s"
        }
        add("$label\t$text")
    }
    fun field(label: String, key: String, fallback: String? = null, unit: String = "") {
        val value = data[key]?.jsonPrimitive?.content?.plus(unit) ?: fallback ?: return
        add("$label\t$value")
    }
    field("协议", "protocol")
    field("请求模型", "requestModel")
    field("聊天辅助", "chatAgent")
    field("OpenUI 判断", "uiDecision")
    field("提示词注入", "uiIncluded")
    field("返回模型", "model", "未返回")
    field("请求强度", "requestEffort", "未指定")
    field("返回强度", "effort", "未返回")
    field("思考字段", "fields", "未返回")
    duration("思考时长", "thinkingMs")
    duration("正文首字", "firstTextMs")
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
    add("缓存命中率\t$rate")
    field("缓存读取", "cached", unit = " Token")
    if (missed != null) add("缓存未命中\t$missed Token")
    field("缓存写入", "cacheWrite", unit = " Token")
    field("HTTP 状态", "status")
    field("结束原因", "finish")
    field("错误", "error")
}
