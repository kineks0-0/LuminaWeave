package io.github.kineks0_0.luminaweave.platform

interface Platform {
    val name: String
    val supportsTokenizer: Boolean get() = true
}

expect fun getPlatform(): Platform

internal expect val supportsWebPanels: Boolean
