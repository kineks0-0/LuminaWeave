package io.github.kineks0_0.luminaweave.data.local

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class CoverImagesTest {
    @Test
    fun concurrentReadersShareOneDecodedCoverAndOldImagesAreEvicted() = runBlocking {
        val bytes = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", this)
        }.toByteArray()
        val images = LibraryImages(maxBytes = bytes.size + 8 * 8 * 4)
        val first = async { images.load(bytes) }
        val second = async { images.load(bytes) }
        val cover = assertNotNull(first.await())
        assertSame(cover, second.await())
        assertSame(cover, images.cached(bytes))
        assertNull(images.load(byteArrayOf(1, 2, 3)))
        val replacement = bytes.copyOf()
        assertNull(images.cached(replacement))
        assertNotNull(images.load(replacement))
        assertNull(images.cached(bytes))
    }
}
