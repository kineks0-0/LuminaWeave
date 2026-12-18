package io.github.kineks0_0.luminaweave.platform

internal actual val encryptsServiceKeys = false
internal actual fun encodeServiceKey(url: String, value: String) = value.encodeToByteArray()
internal actual fun decodeServiceKey(url: String, value: ByteArray) = value.decodeToString()
