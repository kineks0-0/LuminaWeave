package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

@Composable
internal actual fun AvatarCropDialog(dismiss: () -> Unit, content: @Composable (fullscreen: Boolean) -> Unit) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        content(false)
    }
}

internal actual fun ImageBitmap.avatarPng(crop: IntRect, original: ByteArray?): ByteArray {
    val source = if (original == null) Image.makeFromBitmap(asSkiaBitmap()) else Image.makeFromEncoded(original)
    return source.use {
        val rect = crop.inOriginal(IntSize(width, height), source.width, source.height)
        val side = minOf(rect.width, 4096)
        Surface.makeRasterN32Premul(side, side).use { surface ->
            val scale = side.toFloat() / rect.width
            surface.canvas.scale(scale, scale)
            surface.canvas.drawImage(source, -rect.left.toFloat(), -rect.top.toFloat())
            surface.makeImageSnapshot().use { checkNotNull(it.encodeToData()).use { data -> data.bytes } }
        }
    }
}
