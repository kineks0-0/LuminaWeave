package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.domain.llm.ModelRequest
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.ui.chat.components.request.RequestContent
import io.github.kineks0_0.luminaweave.ui.chat.components.request.requestDuration
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ModelRequest.status get() = when {
    trace == null -> "进行中"
    error == "已停止" -> "已停止"
    error != null -> "失败"
    else -> "成功"
}

@Composable
internal fun ModelRequestsPage(log: RequestLog, inMs: Boolean, close: () -> Unit) {
    val requests by log.records.collectAsState()
    var selected by remember(log) { mutableStateOf<Long?>(null) }
    var query by remember { mutableStateOf("") }
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    val filtered = remember(requests, query) {
        val term = query.trim()
        if (term.isEmpty()) requests else requests.filter {
            listOf(it.purpose, it.service, it.model, it.status).any { field -> field.contains(term, ignoreCase = true) }
        }
    }
    DetailPage("模型请求", close) {
        SearchRow("搜索用途、服务或模型", query, { query = it })
        if (filtered.isEmpty()) Text(if (requests.isEmpty()) "暂无模型请求" else "没有匹配的请求",
            Modifier.padding(vertical = RowPadding), style = NoteTextStyle)
        LazyColumn {
            items(filtered, key = { it.id }) { request ->
                RequestRow(request, clock.format(Date(request.time)), inMs,
                    Modifier.clickable { selected = request.id })
                HorizontalDivider()
            }
        }
    }
    DetailOverlay(requests.find { it.id == selected }) { request ->
        DetailPage("请求详情", { selected = null }) {
            RequestRow(request, clock.format(Date(request.time)), inMs)
            request.trace?.let { RequestContent(it.overview, it, inMs, fullPage = true) }
        }
    }
}

@Composable
private fun RequestRow(request: ModelRequest, time: String, inMs: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = ItemHeight).padding(vertical = RowPadding),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        Column(Modifier.weight(1f)) {
            Text(request.purpose, style = RowTextStyle)
            val label = listOf(time, request.service, request.model).filter(String::isNotBlank).joinToString(" · ")
            Text(label, style = NoteTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(request.status, style = SectionTextStyle,
                color = if (request.error == null) Ink else MaterialTheme.colorScheme.error)
            request.duration?.let { Text(requestDuration(it, inMs), style = NoteTextStyle) }
        }
    }
}
