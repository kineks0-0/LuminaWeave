package io.github.kineks0_0.luminaweave.platform

import androidx.compose.ui.unit.IntRect
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio

internal expect fun isReadableImage(bytes: ByteArray): Boolean

internal fun cropAvatar(bytes: ByteArray, offset: Float) = cropImage(bytes, ImageRatio.Square, offset)

internal expect fun cropImage(bytes: ByteArray, ratio: ImageRatio, offset: Float = .5f): ByteArray

internal fun ImageRatio.cropBounds(sourceWidth: Int, sourceHeight: Int, offset: Float): IntRect {
    val scale = minOf(sourceWidth / width, sourceHeight / height)
    val left = ((sourceWidth - width * scale) * offset).toInt()
    val top = ((sourceHeight - height * scale) * offset).toInt()
    return IntRect(left, top, left + width * scale, top + height * scale)
}
