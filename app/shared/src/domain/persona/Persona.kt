package io.github.kineks0_0.luminaweave.domain.persona

import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import kotlin.uuid.Uuid

internal data class Persona(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val bioPreview: String,
    val avatar: LibraryImage?,
    private val description: Lazy<String>
) {
    constructor(id: String = Uuid.random().toString(), name: String = "", bio: String = "", avatar: LibraryImage? = null) :
        this(id, name, bio.take(120), avatar, lazyOf(bio))
    val bio get() = description.value
    override fun equals(other: Any?) = this === other || other is Persona && id == other.id &&
        name == other.name && avatar == other.avatar && bio == other.bio
    override fun hashCode() = id.hashCode()

    fun copy(bio: String) = Persona(id, name, bio, avatar)

    val item get() = LibraryItem(id, Kind.Persona, name)
}
