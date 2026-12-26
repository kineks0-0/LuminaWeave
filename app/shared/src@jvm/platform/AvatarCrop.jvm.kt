package io.github.kineks0_0.luminaweave.platform

import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

internal actual fun isReadableImage(bytes: ByteArray) = try {
    Image.makeFromEncoded(bytes).use { it.width > 0 && it.height > 0 }
} catch (_: IllegalArgumentException) { false }

internal actual fun cropImage(bytes: ByteArray, ratio: ImageRatio, offset: Float): ByteArray = Image.makeFromEncoded(bytes).use { source ->
    val rect = ratio.cropBounds(source.width, source.height, offset)
    Surface.makeRasterN32Premul(rect.width, rect.height).use { surface ->
        surface.canvas.drawImage(source, -rect.left.toFloat(), -rect.top.toFloat())
        surface.makeImageSnapshot().use { checkNotNull(it.encodeToData()).use { data -> data.bytes } }
    }
}
