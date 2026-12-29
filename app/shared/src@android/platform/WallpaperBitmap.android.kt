package io.github.kineks0_0.luminaweave.platform

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.Image
import coil3.toBitmap

internal actual fun Image.wallpaperBitmap(): ImageBitmap {
    val bitmap = toBitmap()
    return if (Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false).asImageBitmap()
    } else bitmap.asImageBitmap()
}
