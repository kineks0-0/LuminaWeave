package io.github.kineks0_0.luminaweave.domain.llm

internal enum class ImageRatio(val width: Int, val height: Int, val size: String) {
    Auto(0, 0, ""),
    Square(1, 1, "1024x1024"),
    Portrait(2, 3, "1024x1536"),
    Landscape(3, 2, "1536x1024"),
    Tall(3, 4, "960x1280"),
    Wide(4, 3, "1280x960"),
    Vertical(9, 16, "864x1536"),
    Widescreen(16, 9, "1536x864");

    val label get() = if (this == Auto) "跟随模型" else "$width:$height"

    fun requestSize(allowed: Set<String>?): String {
        if (allowed == null || size in allowed) return size
        return when (this) {
            Widescreen -> listOf("1792x1024", Landscape.size)
            Vertical -> listOf("1024x1792", Portrait.size)
            Wide -> listOf(Landscape.size)
            Tall -> listOf(Portrait.size)
            else -> emptyList()
        }.firstOrNull { it in allowed } ?: size
    }

    companion object {
        fun read(value: String?) = entries.firstOrNull { it.name == value } ?: Auto
    }
}
