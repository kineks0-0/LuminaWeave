package io.github.kineks0_0.luminaweave.platform

import org.jetbrains.skia.Image

internal actual fun isReadableImage(bytes: ByteArray) = try {
    Image.makeFromEncoded(bytes).use { it.width > 0 && it.height > 0 }
} catch (_: IllegalArgumentException) { false }
