package io.github.kineks0_0.luminaweave.domain.plugin.web

internal val DefaultPageHeight = 64..460

internal data class TavernPage(
    val range: IntRange, val html: String, val helper: String? = null, val isolated: Boolean = false,
    val sourceSignature: String? = null
)
