package io.github.kineks0_0.luminaweave.data.local

import androidx.collection.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

internal class LibraryImages(maxBytes: Int = 16 * 1024 * 1024) {
    // 自定义封面以原始字节数组为键，换图后不会命中旧图。
    private val cache = object : LruCache<ByteArray, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: ByteArray, value: ImageBitmap) =
            value.width * value.height * 4 + key.size
    }
    private val decoding = Mutex()

    fun cached(bytes: ByteArray) = cache[bytes]

    suspend fun load(bytes: ByteArray): ImageBitmap? = decoding.withLock {
        cached(bytes) ?: withContext(Dispatchers.Default) {
            runCatching { bytes.decodeToImageBitmap() }.getOrNull()?.also {
                cache.put(bytes, it)
            }
        }
    }
}
