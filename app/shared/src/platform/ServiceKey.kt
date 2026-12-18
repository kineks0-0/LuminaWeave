package io.github.kineks0_0.luminaweave.platform

internal expect val encryptsServiceKeys: Boolean
internal expect fun encodeServiceKey(url: String, value: String): ByteArray
internal expect fun decodeServiceKey(url: String, value: ByteArray): String
