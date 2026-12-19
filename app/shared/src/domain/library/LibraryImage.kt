package io.github.kineks0_0.luminaweave.domain.library

internal sealed interface LibraryImage {
    suspend fun read(): ByteArray?

    class Bytes(val data: ByteArray) : LibraryImage {
        override suspend fun read() = data
    }

    class Stored(val id: String, private val fetch: suspend (String) -> ByteArray?) : LibraryImage {
        override suspend fun read() = fetch(id)
    }
}
