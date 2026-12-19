package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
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
        var reads = 0
        val source = LibraryImage.Stored("role") {
            reads++
            bytes
        }
        val first = async { images.load(source) }
        val second = async { images.load(source) }
        val cover = assertNotNull(first.await())
        assertSame(cover, second.await())
        assertEquals(1, reads)
        assertSame(cover, images.cached(source))
        assertNull(images.load(LibraryImage.Bytes(byteArrayOf(1, 2, 3))))
        val replacement = LibraryImage.Bytes(bytes.copyOf())
        assertNull(images.cached(replacement))
        assertNotNull(images.load(replacement))
        assertNull(images.cached(source))
    }
}
