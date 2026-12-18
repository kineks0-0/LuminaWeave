package io.github.kineks0_0.luminaweave.domain.update

internal const val Project = "kineks0-0/LuminaWeave"
internal const val Repository = "https://github.com/$Project"

internal data class UpdatePreferences(
    val automatic: Boolean = true,
    val prereleases: Boolean = false,
    val checkedAt: Long = 0,
    val ignored: String = ""
)

internal data class Release(val tag: String, val notes: String, val date: String) {
    val url get() = "$Repository/releases/tag/$tag"
}

internal class Version private constructor(
    private val numbers: List<Int>, private val pre: List<String>
) : Comparable<Version> {
    companion object {
        private val format = Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-([\w.-]+))?(?:\+[\w.-]+)?""")

        fun parse(tag: String): Version? {
            val parts = format.matchEntire(tag)?.groupValues ?: return null
            val numbers = parts.slice(1..3).map { it.toIntOrNull() ?: return null }
            return Version(numbers, parts[4].split('.').filter { it.isNotEmpty() })
        }
    }

    val stable get() = pre.isEmpty()

    override fun compareTo(other: Version): Int {
        for (i in numbers.indices) {
            val order = numbers[i].compareTo(other.numbers[i])
            if (order != 0) return order
        }
        if (stable != other.stable) return stable.compareTo(other.stable)
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val a = pre[i]
            val b = other.pre[i]
            if (a == b) continue
            val x = a.toIntOrNull()
            val y = b.toIntOrNull()
            return when {
                x == null && y == null -> a.compareTo(b)
                x == null -> 1
                y == null -> -1
                else -> x.compareTo(y)
            }
        }
        return pre.size.compareTo(other.pre.size)
    }
}
