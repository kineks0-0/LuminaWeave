package io.github.kineks0_0.luminaweave.data.local

import androidx.collection.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

internal class LibraryImages(maxBytes: Int = 16 * 1024 * 1024) {
    // 同一张图共用缓存，换图时使用新的图片引用。
    private val cache = object : LruCache<LibraryImage, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: LibraryImage, value: ImageBitmap) =
            value.width * value.height * 4 + ((key as? LibraryImage.Bytes)?.data?.size ?: 0)
    }
    private val decoding = Mutex()

    fun cached(image: LibraryImage) = cache[image]

    suspend fun load(image: LibraryImage): ImageBitmap? = decoding.withLock {
        cached(image) ?: withContext(Dispatchers.Default) {
            val bytes = image.read() ?: return@withContext null
            runCatching { bytes.decodeToImageBitmap() }.getOrNull()?.also {
                cache.put(image, it)
            }
        }
    }
}
