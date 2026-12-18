package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem

internal data class BookRow(
    val item: LibraryItem, val cover: ByteArray?, val firstOwner: Role?,
    val entries: Int, val owners: Int, val global: Boolean
)

internal fun LibraryData.bookRows(): List<BookRow> {
    val owners = books.groupBy({ it.second }, { it.first })
    val global = globalBooks.toSet()
    return items.filter { it.kind == Kind.Book }.map { item ->
        val book = worldBooks[item.id]
        val roles = owners[item.id].orEmpty().distinctBy { it.id }
        BookRow(item, book?.cover, roles.firstOrNull(), book?.entries?.size ?: 0, roles.size, item.id in global)
    }
}
