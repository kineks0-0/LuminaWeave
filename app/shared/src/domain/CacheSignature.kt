package io.github.kineks0_0.luminaweave.domain

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray

// 阶段算法变化时调整对应版本。摘要只作缓存索引，避免另存一份原文和脚本。
internal fun signature(text: String, options: JsonArray): String {
    val digest = MessageDigest.getInstance("MD5")
    digest.update(options.toString().toByteArray())
    return digest.digest(text.toByteArray()).toHexString()
}
