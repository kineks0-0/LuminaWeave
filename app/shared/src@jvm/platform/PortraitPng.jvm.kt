package io.github.kineks0_0.luminaweave.platform

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

internal actual fun portraitPng(image: ByteArray?, initial: String): ByteArray {
    if (image != null) return Image.makeFromEncoded(image).use { source ->
        Surface.makeRasterN32Premul(source.width, source.height).use { surface ->
            surface.canvas.drawImage(source, 0f, 0f)
            surface.makeImageSnapshot().use { checkNotNull(it.encodeToData()).use { data -> data.bytes } }
        }
    }
    val bitmap = BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB)
    with(bitmap.createGraphics()) {
        color = Color(0xe0f2ef)
        fillRect(0, 0, 512, 512)
        color = Color(0x17695e)
        font = Font(Font.SANS_SERIF, Font.PLAIN, 200)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        drawString(initial, (512 - fontMetrics.stringWidth(initial)) / 2, (512 + fontMetrics.ascent - fontMetrics.descent) / 2)
        dispose()
    }
    return ByteArrayOutputStream().use {
        ImageIO.write(bitmap, "png", it)
        it.toByteArray()
    }
}
