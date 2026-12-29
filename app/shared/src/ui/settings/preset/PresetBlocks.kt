package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.data.local.exchange.unsupportedMarkers
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*

internal fun PromptSettings.showCompressionWarning(module: PresetModule) =
    module == PresetModule.Compression && compression.blocks.none { it.enabled && it.text.isNotBlank() }

internal fun PromptSettings.unattachedDrafts(module: PresetModule) =
    drafts.filter { it.module == module && order(module).none(it::matches) }

@Composable
internal fun PresetBlocks(
    settings: PromptSettings, module: PresetModule, scroll: LazyListState, search: String?,
    edit: (PromptDraft) -> Unit, update: (PromptSettings) -> Unit
) {
    val compressing = module == PresetModule.Compression
    val query = search.orEmpty().trim()
    val list = if (search == null) scroll else remember(query) { LazyListState() }
    val revealMotion = motionTween<Float>(TransitionMillis)
    val markers = remember(settings.tavernSource, module) {
        if (module == PresetModule.Chat) settings.tavernSource?.let(::unsupportedMarkers).orEmpty() else emptyList()
    }
    val unsupported = markers.filter { it.title.contains(query, true) || it.id.contains(query, true) }
    val order = remember(settings) { settings.order(module) }
    val drafts = settings.drafts.filter { it.module == module }
    val newDrafts = settings.unattachedDrafts(module).filter { it.title.contains(query, true) }
    val results = remember(order, query, drafts) {
        order.withIndex().filter { (_, block) ->
            block.type != BlockType.Format && (query.isEmpty() || block.label(compressing).contains(query, true) ||
                block.text.contains(query, true) || drafts.any { it.matches(block) && it.title.contains(query, true) })
        }
    }
    val warning = search == null && settings.showCompressionWarning(module)
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = GroupSpacing)) {
        if (warning) item { Text("请启用至少一条压缩提示词", color = MaterialTheme.colorScheme.error) }
        if (results.isEmpty() && unsupported.isEmpty() && newDrafts.isEmpty()) item {
            Text(if (query.isBlank()) "暂无提示词" else "没有匹配的提示词", Modifier.padding(vertical = RowPadding), style = SectionTextStyle)
        }
        items(results, key = { (_, block) -> block.entry?.id ?: block.type }) { (index, block) ->
            val pending = drafts.find { it.matches(block) }
            val label = block.label(compressing)
            val paused = block.bookGroup && !settings.worldBooks
            var expanded by remember { mutableStateOf(false) }
            if (expanded) LaunchedEffect(Unit) {
                list.revealExpansion(block.entry?.id ?: block.type, revealMotion)
            }
            HorizontalDivider()
            Column(if (block.editable) Modifier.clickable(onClickLabel = if (expanded) "收起正文" else "展开正文") { expanded = !expanded }
                else Modifier) {
                Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                    block.SourceMark(compressing, settings.worldBooks)
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(highlighted(label, query), Modifier.weight(1f, fill = false), style = RowTextStyle,
                            color = if (paused || !block.enabled) Muted else Ink,
                            maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                        if (block.editable) {
                            Spacer(Modifier.width(Spacing.Xs.size))
                            DisclosureArrow(expanded, IconSizes.Small, vertical = true)
                        }
                    }
                    if (block.editable) IconButton({
                        edit(pending ?: PromptDraft(module, block.entry?.id, label, block.text,
                            block.entry?.let { block.messageRole(compressing) }))
                    }) { Glyph(AppIcons.Edit, "编辑$label", IconSizes.Compact, Muted) }
                    when {
                        paused -> Text("已暂停", style = NoteTextStyle)
                        block.type == BlockType.Turn -> Text("必选", style = NoteTextStyle)
                        else -> SwitchControl("启用$label", block.enabled, compact = true) {
                            update(settings.replaceBlock(index, block.copy(enabled = it), module))
                        }
                    }
                }
                if (block.editable) {
                    val role = block.entry?.let { block.messageRole(compressing).label }
                    val meta = listOfNotNull(role, pending?.let { "有草稿" }).joinToString(" · ")
                    if (!expanded) {
                        val snippet = remember(block.text, query) {
                            val start = (block.text.indexOf(query, ignoreCase = true) - 5).coerceAtLeast(0)
                            val part = block.text.substring(start, minOf(block.text.length, start + 180)).trim().replace('\n', ' ')
                            if (start > 0) "…$part" else part.ifEmpty { "暂无内容" }
                        }
                        Text(highlighted(listOf(meta, snippet).filter { it.isNotEmpty() }.joinToString(" · "), query),
                            Modifier.padding(start = RowPadding, bottom = RowPadding),
                            style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Expandable(expanded, Modifier.padding(bottom = RowPadding)) {
                        if (meta.isNotEmpty()) Text(meta, style = NoteTextStyle)
                        Text(highlighted(block.text.ifBlank { "暂无内容" }, query), style = ReadingTextStyle)
                    }
                }
            }
        }
        items(newDrafts, key = { requireNotNull(it.id) }) { draft ->
            HorizontalDivider()
            val label = draft.title.ifBlank { "未命名提示词" }
            Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight).clickable { edit(draft) },
                verticalAlignment = Alignment.CenterVertically) {
                Text(highlighted(label, query), Modifier.weight(1f), style = RowTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(AppIcons.Edit, "编辑$label", IconSizes.Compact, Muted)
                Text("草稿", Modifier.padding(start = IconGap), style = NoteTextStyle)
            }
        }
        items(unsupported) { marker ->
            HorizontalDivider()
            UnsupportedRow(marker.title, "暂不支持预设占位符：${marker.id}", marker.enabled)
        }
    }
}

@Composable
private fun highlighted(value: String, query: String) = buildAnnotatedString {
    append(value)
    if (query.isNotEmpty()) {
        val style = SpanStyle(color = OnSearchHighlight, background = SearchHighlight, fontWeight = Title)
        var index = value.indexOf(query, ignoreCase = true)
        while (index >= 0) {
            addStyle(style, index, index + query.length)
            index = value.indexOf(query, index + query.length, ignoreCase = true)
        }
    }
}
