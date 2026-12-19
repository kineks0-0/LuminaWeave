package io.github.kineks0_0.luminaweave.domain.library

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex

private val imageSequence = AtomicLong()

internal sealed class LibraryImage {
    // 换图会创建新引用，即使角色或世界书 ID 不变也不会命中旧图。
    val cacheKey = "library:${imageSequence.incrementAndGet()}"
    val loading = Mutex()

    abstract suspend fun read(): ByteArray?

    class Bytes(val data: ByteArray) : LibraryImage() {
        override suspend fun read() = data
    }

    class Stored(val id: String, private val fetch: suspend (String) -> ByteArray?) : LibraryImage() {
        override suspend fun read() = fetch(id)
    }
}
