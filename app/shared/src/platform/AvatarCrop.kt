package io.github.kineks0_0.luminaweave.platform

internal expect fun isReadableImage(bytes: ByteArray): Boolean

internal expect fun cropAvatar(bytes: ByteArray, offset: Float): ByteArray
