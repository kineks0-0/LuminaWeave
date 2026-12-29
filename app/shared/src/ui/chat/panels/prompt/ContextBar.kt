package io.github.kineks0_0.luminaweave.ui.chat.panels.prompt

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.util.lerp
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.components.promptSourceColor
import io.github.kineks0_0.luminaweave.ui.theme.*

private val AvailableColor = Palette.Gray400
private val RestrictedColor = Palette.Gray500

private fun DrawScope.outputStripes(start: Float = 0f, end: Float = size.width) {
    if (start >= end) return
    clipRect(left = start, right = end) {
        drawRect(Palette.Gray700)
        val step = Spacing.Xs.size.toPx()
        var x = end + size.height
        while (x > start) {
            drawLine(Palette.Gray500, Offset(x - size.height, size.height), Offset(x, 0f), StrokeWidth.Strong.toPx())
            x -= step
        }
    }
}

@Composable
internal fun ContextBar(review: PromptReview, model: ChatModel?, expanded: Boolean) {
    val total = review.budget.total
    val capacity = model?.capacity ?: total
    val limit = model?.inputLimit ?: total
    val output = model?.maxOutput ?: 0
    val progress by animateFloatAsState(if (expanded && model != null) 1f else 0f, motionTween(TransitionMillis))
    val error = RemovalInk
    Canvas(Modifier.fillMaxWidth().height(Spacing.Sm.size).clip(CircleShape)) {
        val width = size.width
        // 以同一进度移动所有分界，收起时各来源恰好占满整条。
        fun boundary(tokens: Int) = lerp(width, width * tokens / capacity, progress)
        val usedEnd = boundary(total.coerceAtMost(capacity))
        val inputEnd = boundary(limit)
        val outputEnd = boundary((total + output).coerceAtMost(capacity))
        val availableStart = boundary(capacity - (limit - total).coerceAtLeast(0))
        fun segment(start: Float, end: Float, color: Color) {
            if (end > start) drawRect(color, Offset(start, 0f), Size(end - start, size.height))
        }
        var start = 0f
        for (group in review.sources) {
            val end = start + usedEnd * group.tokens / total
            segment(start, end, promptSourceColor(group.source))
            start = end
        }
        segment(inputEnd, usedEnd, error)
        outputStripes(usedEnd, outputEnd)
        segment(outputEnd, availableStart, RestrictedColor)
        segment(availableStart, width, AvailableColor)
    }
}

@Composable
internal fun ContextBreakdown(model: ChatModel, total: Int, unit: TokenUnit, hasOptional: Boolean, extra: Int?) {
    fun amount(tokens: Int) = unit.format(tokens).removeSuffix(" Token")
    val available = (model.inputLimit - total).coerceAtLeast(0)
    val restricted = model.capacity - model.maxOutput - model.inputLimit
    FlowRow(Modifier.fillMaxWidth().padding(top = Spacing.Xs.size),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
        Text("总上下文 ${amount(model.capacity)}", style = NoteTextStyle)
        ContextAmount("预留输出 ${amount(model.maxOutput)}") { outputStripes() }
        if (restricted > 0) ContextAmount("受限 ${amount(restricted)}") { drawRect(RestrictedColor) }
        ContextAmount("可用 ${amount(available)}") { drawRect(AvailableColor) }
    }
    if (hasOptional) FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
        Text("OpenUI 按需 ${extra?.let(unit::signed)?.removeSuffix(" Token") ?: "…"}", style = NoteTextStyle)
        if (extra != null) {
            val left = model.inputLimit - total - extra
            if (left < 0) Text("启用后超出 ${amount(-left)}", color = RemovalInk, style = NoteTextStyle)
            else Text("启用后可用 ${amount(left)}", style = NoteTextStyle)
        }
    }
}

@Composable
private fun ContextAmount(label: String, mark: DrawScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
        Canvas(Modifier.size(Spacing.Sm.size).clip(CircleShape), onDraw = mark)
        Text(label, style = NoteTextStyle)
    }
}
