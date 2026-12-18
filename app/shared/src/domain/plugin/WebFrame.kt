package io.github.kineks0_0.luminaweave.domain.plugin

internal data class WebFrameKey(val chat: Int, val branch: Int, val message: Int, val revision: Int, val index: Int)

internal data class WebFrameSize(val width: Int, val height: Int, val replyHeight: Int, val layout: String, val bytes: Int = 0)
