package io.github.kineks0_0.luminaweave.data.local.library

import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class CoverImagesTest {
    @Test
    fun concurrentReadersShareThumbnailAndReplacementBypassesCache() = runBlocking<Unit> {
        val bytes = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(1024, 1024, BufferedImage.TYPE_INT_ARGB), "png", this)
        }.toByteArray()
        val context = PlatformContext.INSTANCE
        val images = libraryImageLoader(context)
        suspend fun load(image: LibraryImage, size: Int = 128) =
            images.execute(ImageRequest.Builder(context).data(image).size(size).build())

        var reads = 0
        val source = LibraryImage.Stored("role") {
            reads++
            bytes
        }
        try {
            val first = async { load(source) }
            val second = async { load(source) }
            val cover = assertIs<SuccessResult>(first.await())
            assertEquals(128, cover.image.width)
            assertSame(cover.image, assertIs<SuccessResult>(second.await()).image)
            assertEquals(DataSource.MEMORY_CACHE, assertIs<SuccessResult>(load(source)).dataSource)
            assertEquals(1, reads)
            assertEquals(512, assertIs<SuccessResult>(load(source, 512)).image.width)
            val replacement = LibraryImage.Stored("role") { bytes }
            assertEquals(DataSource.DISK, assertIs<SuccessResult>(load(replacement)).dataSource)
            assertIs<ErrorResult>(load(LibraryImage.Bytes(byteArrayOf(1, 2, 3))))
        } finally {
            images.shutdown()
        }
    }
}
