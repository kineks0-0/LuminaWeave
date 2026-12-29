package io.github.kineks0_0.luminaweave.ui.library.worldbook

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.render.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.render.markdownExcerpt
import io.github.kineks0_0.luminaweave.ui.theme.*

internal fun WorldEntry.matchesSearch(query: String) = query.isBlank() || title.contains(query, true) ||
    text.contains(query, true) || keys.any { it.contains(query, true) } || secondaryKeys.any { it.contains(query, true) }

private fun WorldEntry.preview(query: String): String {
    val hit = if (query.isBlank()) 0 else text.indexOf(query, ignoreCase = true)
    if (hit < 0) {
        keys.firstOrNull { it.contains(query, true) }?.let { return it }
        secondaryKeys.firstOrNull { it.contains(query, true) }?.let { return it }
    }
    val start = (hit - 4).coerceAtLeast(0)
    val snippet = markdownExcerpt(text.substring(start, minOf(text.length, start + 180))).trim().replace('\n', ' ')
    return if (start > 0) "…$snippet" else snippet
}

@Composable
private fun EntryPreview(entry: WorldEntry, query: String, pending: Boolean, expand: () -> Unit) {
    val locked = entry.unsupported
    val warning = WarningInk
    val snippet = remember(entry, query) { if (locked != null) "已停用 · $locked" else entry.preview(query) }
    val hit = if (query.isBlank()) -1 else snippet.indexOf(query, ignoreCase = true)
    val highlight = SearchHighlight
    val onHighlight = OnSearchHighlight
    Row(Modifier.fillMaxWidth().clickable(onClick = expand).heightIn(min = Spacing.Xxxl.size).padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (locked != null) {
            Glyph(AppIcons.Lock, size = IconSizes.Small, tint = warning)
            Spacer(Modifier.width(Spacing.Xs.size))
        } else {
            Text(if (entry.constant) "常驻" else if (entry.rules.aiCondition != null) "AI 条件" else "关键词", style = NoteTextStyle)
            Spacer(Modifier.width(10.dp))
        }
        Text(buildAnnotatedString {
            append(snippet)
            if (hit >= 0) addStyle(SpanStyle(color = onHighlight, background = highlight, fontWeight = Title), hit, hit + query.length)
        }, Modifier.weight(1f), style = SectionTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when {
                locked != null -> warning
                !entry.enabled -> Muted
                else -> Ink
            })
        if (pending) Text("有草稿", Modifier.padding(start = 6.dp), style = NoteTextStyle, color = Muted)
    }
}

@Composable
internal fun EntryRow(
    entry: WorldEntry, query: String, pending: Boolean, expanded: Boolean, canToggle: Boolean,
    expand: () -> Unit, edit: () -> Unit, read: () -> Unit, toggle: (Boolean) -> Unit
) {
    val transition = updateTransition(expanded)
    val resize = motionTween<IntSize>(TransitionMillis)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.title.ifBlank { "未命名条目" },
                Modifier.weight(1f).clickable(onClick = expand).animateContentSize(resize)
                    .heightIn(min = TouchTarget).wrapContentHeight(),
                style = SubheadingStyle,
                color = if (entry.enabled && entry.unsupported == null) Ink else Muted,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            if (pending && expanded) Text("有草稿", style = NoteTextStyle, color = Muted)
            IconButton(edit) { Glyph(AppIcons.Edit, "编辑${entry.title}", IconSizes.Compact, Muted) }
            SwitchControl("启用${entry.title}", entry.enabled, enabled = canToggle && entry.unsupported == null,
                compact = true, change = toggle)
        }
        val scale = LocalMotionScale.current
        transition.AnimatedContent(transitionSpec = {
            val exitTime = (TransitionMillis - FeedbackMillis) * scale
            val enter = fadeIn(tween(FeedbackMillis * scale, delayMillis = exitTime))
            (enter togetherWith fadeOut(tween(exitTime))).using(SizeTransform { _, _ -> resize })
        }) { open ->
            if (open) Column(Modifier.padding(bottom = RowPadding)) {
                EntryContent(entry, read)
            } else EntryPreview(entry, query, pending, expand)
        }
    }
}

@Composable
internal fun EntryContent(entry: WorldEntry, read: (() -> Unit)? = null) {
    MarkdownBody(entry.text, Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 6.dp),
        LocalTextStyle.current.merge(ReadingTextStyle))
    Row {
        Column(Modifier.weight(1f)) {
            val rules = entry.rules
            when {
                entry.unsupported != null -> EntryRule("触发", "已停用 · ${entry.unsupported}")
                entry.constant -> EntryRule("触发", "常驻")
                else -> {
                    rules.aiCondition?.let { EntryRule("AI 条件", it) }
                    if (entry.keys.isNotEmpty()) EntryRule("关键词", entry.keys.joinToString("、"))
                    if (entry.secondaryKeys.isNotEmpty()) {
                        EntryRule("附加", "${entry.condition.label} · ${entry.secondaryKeys.joinToString("、")}")
                    }
                    EntryRule("匹配", buildList {
                        add(when (rules.regex) { null -> "自动识别"; true -> "正则表达式"; false -> "普通文本" })
                        if (rules.regex != true && rules.whole) add("整词")
                        if (entry.caseSensitive) add("区分大小写")
                        add(entry.scanDepth?.let { "最近 $it 条" } ?: "跟随全局")
                    }.joinToString(" · "))
                }
            }
            EntryRule("插入", when {
                entry.position != BookPosition.Default -> entry.placement
                entry.insertionOrder == null -> "默认"
                else -> "默认 · ${entry.placement}"
            })
            EntryRule("时效", rules.timing)
            EntryRule("递归", rules.recursion)
            EntryRule("互斥", rules.groupSummary)
        }
        if (read != null) IconButton(read, Modifier.offset(y = (-9).dp)) {
            Glyph(AppIcons.Expand, "全屏阅读", IconSizes.Compact, Muted)
        }
    }
}

@Composable
private fun EntryRule(label: String, value: String) {
    if (value.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = EntryRuleStyle, color = Muted)
        Text(value, style = EntryRuleStyle, color = Muted)
    }
}
