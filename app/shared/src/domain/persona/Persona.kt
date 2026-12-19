package io.github.kineks0_0.luminaweave.domain.persona

import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import kotlin.uuid.Uuid

internal data class Persona(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val bio: String = "",
    val avatar: LibraryImage? = null
) {
    val item get() = LibraryItem(id, Kind.Persona, name)
}
