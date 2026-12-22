package io.github.kineks0_0.luminaweave.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

internal actual fun isReadableImage(bytes: ByteArray): Boolean {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    return options.outWidth > 0 && options.outHeight > 0
}

internal actual fun cropAvatar(bytes: ByteArray, offset: Float): ByteArray {
    val source = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    val size = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, ((source.width - size) * offset).toInt(),
        ((source.height - size) * offset).toInt(), size, size)
    return ByteArrayOutputStream().use {
        check(square.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }
}
