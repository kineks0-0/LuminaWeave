package io.github.kineks0_0.luminaweave.ui.chat.components.request

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.SearchRow
import io.github.kineks0_0.luminaweave.ui.theme.*

internal data class SearchHit(val row: Int, val start: Int)

internal fun findHits(rows: List<String>, query: String): List<SearchHit> = buildList {
    if (query.isBlank()) return@buildList
    rows.forEachIndexed { row, text ->
        var offset = text.indexOf(query, ignoreCase = true)
        while (offset >= 0) {
            add(SearchHit(row, offset))
            offset = text.indexOf(query, offset + query.length, ignoreCase = true)
        }
    }
}

@Stable
internal class ReadingSearch {
    var open by mutableStateOf(false)
    var query by mutableStateOf("")
        private set
    var index by mutableIntStateOf(0)
        private set

    fun toggle() {
        open = !open
        change("")
    }

    fun change(text: String) {
        query = text
        index = 0
    }

    @Composable
    fun Bar(hint: String, hits: List<SearchHit>, modifier: Modifier = Modifier, autoFocus: Boolean = true) {
        SearchRow(hint, query, ::change, modifier, autoFocus = autoFocus) {
            if (query.isNotBlank()) {
                val position = if (hits.isEmpty()) 0 else index.coerceAtMost(hits.lastIndex) + 1
                Text("$position/${hits.size}", Modifier.padding(start = Spacing.Sm.size), style = NoteTextStyle)
                IconButton({ index = (position + hits.size - 2) % hits.size }, enabled = hits.size > 1) {
                    Glyph(AppIcons.ChevronLeft, "上一个匹配", IconSizes.Medium)
                }
                IconButton({ index = position % hits.size }, enabled = hits.size > 1) {
                    Glyph(AppIcons.ChevronRight, "下一个匹配", IconSizes.Medium)
                }
            }
        }
    }
}

/** 列表先定位到行，再让长段落内的当前命中滚入可见区域。 */
@Composable
internal fun ReadingText(
    text: AnnotatedString, query: String, active: Int?, style: TextStyle,
    modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE
) {
    val background = SearchHighlight
    val foreground = OnSearchHighlight
    val highlighted = remember(text, query, active, background, foreground) {
        if (query.isBlank()) text else buildAnnotatedString {
            append(text)
            for (hit in findHits(listOf(text.text), query)) {
                val current = active == hit.start
                addStyle(SpanStyle(background = background, color = foreground,
                    fontWeight = if (current) Title else null,
                    textDecoration = if (current) TextDecoration.Underline else null), hit.start, hit.start + query.length)
            }
        }
    }
    if (active == null) {
        Text(highlighted, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    } else {
        val bring = remember { BringIntoViewRequester() }
        var bounds by remember(active, text) { mutableStateOf<Rect?>(null) }
        Text(highlighted, modifier.bringIntoViewRequester(bring), style = style, onTextLayout = { layout ->
            bounds = layout.getBoundingBox(active)
        })
        LaunchedEffect(bounds) { bounds?.let { bring.bringIntoView(it) } }
    }
}
