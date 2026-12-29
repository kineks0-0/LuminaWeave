package io.github.kineks0_0.luminaweave.ui.chat.components.composer

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal expect fun predictionKeyboardActive(): Boolean

@Composable
internal fun PredictionLayout(
    draft: String, hint: String, expanded: Boolean, draftHeight: Int, draftLines: Int,
    modifier: Modifier = Modifier, editor: @Composable () -> Unit
) {
    val height = with(LocalDensity.current) { ComposerTextStyle.lineHeight.toDp() * ComposerLines }
    val scroll = if (hint.isNotEmpty()) {
        val start = with(LocalDensity.current) { (draftHeight - height.roundToPx()).coerceAtLeast(0) }
        Modifier.verticalScroll(rememberScrollState(start))
    } else Modifier
    Box(modifier.fillMaxWidth().animateContentSize(motionTween(260)).heightIn(max = height).then(scroll)) {
        editor()
        // 草稿变化时立即丢弃上一条候选，避免淡出内容盖住新输入。
        key(draft) {
            Crossfade(hint to expanded, animationSpec = motionTween(FeedbackMillis)) { (text, full) ->
                when {
                    text.isNotEmpty() -> InlinePrediction(draft, text, full, draftLines)
                    draft.isEmpty() -> Text("说点什么…", color = ComposerHint, style = RowTextStyle,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun InlinePrediction(draft: String, hint: String, expanded: Boolean, draftLines: Int) {
    val label = if (draft.isEmpty()) "空格补全" else "双击空格补全"
    val text = buildAnnotatedString {
        // 与编辑器共用排版，正文只由编辑器绘制。
        if (draft.isNotEmpty()) withStyle(SpanStyle(color = Color.Transparent)) {
            append(draft)
            append('\u200B') // 允许续写的首个单词独立换行。
        }
        append(hint)
        if (expanded) appendInlineContent("space", label)
    }
    if (!expanded) {
        // 预览只占草稿末行剩余的空间。
        Text(text, Modifier.clearAndSetSemantics { contentDescription = hint },
            style = ComposerTextStyle, color = ComposerHint, maxLines = draftLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val badge = InlineTextContent(
        Placeholder((label.length * 12 + 16).sp, 20.sp, PlaceholderVerticalAlign.TextCenter)
    ) {
        Box(Modifier.padding(start = 4.dp).fillMaxSize().background(ComposerOutline, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center) {
            Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = Muted, maxLines = 1)
        }
    }
    Text(
        text, Modifier.clearAndSetSemantics { contentDescription = "$hint $label" },
        style = ComposerTextStyle, color = ComposerHint, inlineContent = mapOf("space" to badge)
    )
}
