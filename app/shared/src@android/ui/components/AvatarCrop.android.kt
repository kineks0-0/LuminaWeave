package io.github.kineks0_0.luminaweave.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.github.kineks0_0.luminaweave.ui.theme.PageSurface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream

@Composable
internal actual fun AvatarCropDialog(dismiss: () -> Unit, content: @Composable (fullscreen: Boolean) -> Unit) {
    val fullscreen = LocalConfiguration.current.smallestScreenWidthDp < 600
    val properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
        decorFitsSystemWindows = !fullscreen)
    Dialog(dismiss, properties) {
        if (fullscreen) {
            val view = LocalView.current
            val window = (view.parent as DialogWindowProvider).window
            val darkIcons = PageSurface.luminance() > .5f
            SideEffect {
                @Suppress("DEPRECATION")
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = darkIcons
            }
        }
        content(fullscreen)
    }
}

internal actual fun ImageBitmap.avatarPng(crop: IntRect, original: ByteArray?): ByteArray {
    val image = original?.let { runCatching { it.region(crop, IntSize(width, height)) }.getOrNull() }
        ?: Bitmap.createBitmap(asAndroidBitmap(), crop.left, crop.top, crop.width, crop.height)
    return ByteArrayOutputStream().use {
        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }
}

@Suppress("DEPRECATION")
private fun ByteArray.region(crop: IntRect, preview: IntSize): Bitmap {
    val decoder = checkNotNull(BitmapRegionDecoder.newInstance(this, 0, size, false))
    try {
        // Coil 的预览已应用 EXIF 方向，区域解码器使用文件中的原始坐标。
        val exif = ExifInterface(inputStream())
        val orientation = Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
        val bounds = RectF(0f, 0f, decoder.width.toFloat(), decoder.height.toFloat())
        orientation.mapRect(bounds)
        orientation.postTranslate(-bounds.left, -bounds.top)
        val target = crop.inOriginal(preview, bounds.width().toInt(), bounds.height().toInt())
        val region = RectF(target.left.toFloat(), target.top.toFloat(), target.right.toFloat(), target.bottom.toFloat())
        Matrix().also { orientation.invert(it) }.mapRect(region)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (target.width / inSampleSize > 4096) inSampleSize *= 2
        }
        val pixels = checkNotNull(decoder.decodeRegion(Rect().also { region.round(it) }, options))
        return Bitmap.createBitmap(pixels, 0, 0, pixels.width, pixels.height, orientation, false)
    } finally {
        decoder.recycle()
    }
}
