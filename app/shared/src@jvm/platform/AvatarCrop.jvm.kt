package io.github.kineks0_0.luminaweave.platform

import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

internal actual fun isReadableImage(bytes: ByteArray) = try {
    Image.makeFromEncoded(bytes).use { it.width > 0 && it.height > 0 }
} catch (_: IllegalArgumentException) { false }

internal actual fun cropAvatar(bytes: ByteArray, offset: Float): ByteArray = Image.makeFromEncoded(bytes).use { source ->
    val size = minOf(source.width, source.height)
    Surface.makeRasterN32Premul(size, size).use { surface ->
        surface.canvas.drawImage(source, (size - source.width) * offset, (size - source.height) * offset)
        surface.makeImageSnapshot().use { checkNotNull(it.encodeToData()).use { data -> data.bytes } }
    }
}
