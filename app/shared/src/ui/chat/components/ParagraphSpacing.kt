package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp

internal val LocalParagraphGap = compositionLocalOf { 0 }

// 分块只消耗一次换行，连续空行留在下一块。普通绘制分块不增加段间距。
internal fun blockEnd(text: String, start: Int, limit: Int, paragraphs: Boolean): Int {
    if (!paragraphs) return text.indexOf('\n', start + limit)
    var i = start
    while (i < text.length && text[i] == '\n') i++
    var end = text.indexOf('\n', i)
    while (end >= 0 && end - start < limit) {
        if (text.getOrNull(end + 1) == '\n') return end
        end = text.indexOf('\n', end + 1)
    }
    return end
}

internal fun TextStyle.blockStyle(first: Boolean, last: Boolean): TextStyle {
    if (first && last) return this
    val trim = when {
        first -> LineHeightStyle.Trim.FirstLineTop
        last -> LineHeightStyle.Trim.LastLineBottom
        else -> LineHeightStyle.Trim.None
    }
    return copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, trim))
}

@Composable
internal fun ParagraphText(text: String, modifier: Modifier, style: TextStyle) {
    val gap = LocalParagraphGap.current
    if (gap == 0 || "\n\n" !in text) {
        Text(text, modifier, style = style)
        return
    }
    val blocks = remember(text) { messageBlocks(text, true) }
    Column(modifier) {
        blocks.forEachIndexed { i, part ->
            if (i > 0 && part.startsWith('\n') && part.isNotBlank()) Spacer(Modifier.height(gap.dp))
            Text(part, style = style.blockStyle(i == 0, i == blocks.lastIndex))
        }
    }
}
