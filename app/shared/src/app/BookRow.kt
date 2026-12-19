package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem

internal class BookRow(
    val item: LibraryItem, val book: WorldBook?, val firstOwner: Role?,
    val owners: Int, val global: Boolean
)

internal fun LibraryData.bookRows(): List<BookRow> {
    val owners = books.groupBy({ it.second }, { it.first })
    val global = globalBooks.toSet()
    return items.filter { it.kind == Kind.Book }.map { item ->
        val book = worldBooks[item.id]
        val roles = owners[item.id].orEmpty().distinctBy { it.id }
        BookRow(item, book, roles.firstOrNull(), roles.size, item.id in global)
    }
}
