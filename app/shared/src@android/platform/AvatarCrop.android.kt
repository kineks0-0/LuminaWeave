package io.github.kineks0_0.luminaweave.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import java.io.ByteArrayOutputStream

internal actual fun isReadableImage(bytes: ByteArray): Boolean {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    return options.outWidth > 0 && options.outHeight > 0
}

internal actual fun cropImage(bytes: ByteArray, ratio: ImageRatio, offset: Float): ByteArray {
    val source = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    val rect = ratio.cropBounds(source.width, source.height, offset)
    val cropped = Bitmap.createBitmap(source, rect.left, rect.top, rect.width, rect.height)
    return ByteArrayOutputStream().use {
        check(cropped.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }
}
