package io.github.kineks0_0.luminaweave.plugins

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.sdk.*

object RoleShelf : HomePlugin {
    override val id = "luminaweave.role-shelf"
    override val name = "角色书架"

    @Composable
    override fun Home(books: List<Book>, cover: @Composable (String, Modifier) -> Unit, open: (String) -> Unit) {
        val search = remember { TextFieldState() }
        val query = search.text.toString()
        var alphabetical by remember { mutableStateOf(false) }
        val visible = remember(books, query, alphabetical) {
            val term = query.trim()
            val matches = if (term.isEmpty()) books else books.filter { it.name.contains(term, ignoreCase = true) }
            if (alphabetical) matches.sortedBy { it.name.lowercase() } else matches
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val colors = MaterialTheme.colorScheme
                BasicTextField(search, Modifier.weight(1f), lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(colors.primary),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    decorator = { input ->
                        Box(Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.large)
                            .padding(horizontal = 16.dp, vertical = 12.dp)) {
                            if (query.isEmpty()) Text("搜索角色", color = colors.onSurfaceVariant)
                            input()
                        }
                    })
                TextButton({ alphabetical = !alphabetical }) { Text(if (alphabetical) "默认排序" else "按名称排序") }
            }
            if (visible.isEmpty()) Text(if (books.isEmpty()) "书架暂无角色" else "没有匹配的角色", Modifier.padding(16.dp))
            LazyVerticalGrid(GridCells.Adaptive(116.dp), contentPadding = PaddingValues(vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(visible, key = { it.id }) { book ->
                    Column(Modifier.clip(MaterialTheme.shapes.medium).clickable { open(book.id) }) {
                        cover(book.id, Modifier.fillMaxWidth().aspectRatio(.72f).clip(MaterialTheme.shapes.medium))
                        Text(book.name, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
