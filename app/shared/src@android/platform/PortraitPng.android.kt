package io.github.kineks0_0.luminaweave.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import java.io.ByteArrayOutputStream

internal actual fun portraitPng(image: ByteArray?, initial: String): ByteArray {
    val bitmap = if (image != null) {
        requireNotNull(BitmapFactory.decodeByteArray(image, 0, image.size))
    } else {
        Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(0xffe0f2ef.toInt())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xff17695e.toInt()
                textSize = 200f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(initial, 256f, 256f - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }
    return ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }
}
