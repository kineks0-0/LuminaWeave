package io.github.kineks0_0.luminaweave.domain.worldbook

import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.regex.Expression
import io.github.kineks0_0.luminaweave.domain.regex.isPattern
import io.github.kineks0_0.luminaweave.domain.regex.macroToken
import io.github.kineks0_0.luminaweave.domain.regex.matchesSomewhere

internal const val UnsupportedDirective = "暂不支持条目指令："
internal const val DefaultScanDepth = 5

internal enum class BookPosition(val label: String) {
    Default("默认"), BeforeCharacter("角色设定前"), AfterCharacter("角色设定后"), AtDepth("指定深度"), Outlet("命名插槽")
}

internal enum class KeyCondition(val label: String) {
    AnyOf("至少一个出现"), AllOf("全部出现"), NoneOf("都不出现"), NotAll("至少缺少一个");

    fun accepts(found: Int, total: Int) = total == 0 || when (this) {
        AnyOf -> found > 0
        AllOf -> found == total
        NoneOf -> found == 0
        NotAll -> found < total
    }
}

/** 随卡世界书作为独立资料保存，解除关联后仍可由其他角色引用。 */
internal data class WorldBook(
    val id: String,
    val title: String,
    val entries: List<WorldEntry> = emptyList(),
    private val original: Lazy<String>,
    val cover: LibraryImage? = null
) {
    constructor(id: String, title: String, entries: List<WorldEntry> = emptyList(),
                originalJson: String = "", cover: LibraryImage? = null) :
        this(id, title, entries, lazyOf(originalJson), cover)
    val originalJson get() = original.value
    override fun equals(other: Any?) = this === other || other is WorldBook && id == other.id &&
        title == other.title && cover == other.cover && entries == other.entries && originalJson == other.originalJson
    override fun hashCode() = id.hashCode()


    // 每本书独立排序，同序保留原先的条目顺序，未指定的排在最后。
    val orderedEntries by lazy { entries.sortedBy { it.insertionOrder ?: Double.POSITIVE_INFINITY } }
}

internal data class EntryRules(
    val regex: Boolean? = null,
    val whole: Boolean = false,
    val depth: Int = 4,
    val role: PromptRole = PromptRole.System,
    val probability: Double = 100.0,
    val delay: Int = 0,
    val sticky: Int = 0,
    val cooldown: Int = 0,
    val recursionOnly: Boolean = false,
    val excludeRecursion: Boolean = false,
    val preventRecursion: Boolean = false,
    val group: String = "",
    val weight: Int = 100,
    val priority: Boolean = false,
    val outlet: String = "",
    val originalIndex: Int? = null,
    val aiCondition: String? = null,
    val allowAgent: Boolean = true
)

internal data class WorldEntry(
    val title: String = "",
    val text: String = "",
    val keys: List<String> = emptyList(),
    val constant: Boolean = false,
    val enabled: Boolean = true,
    val caseSensitive: Boolean = false,
    val unsupported: String? = null,
    val originalRule: String? = unsupported,
    val secondaryKeys: List<String> = emptyList(),
    val condition: KeyCondition = KeyCondition.AnyOf,
    val scanDepth: Int? = null,
    val position: BookPosition = BookPosition.Default,
    val insertionOrder: Double? = null,
    val rules: EntryRules = EntryRules()
) {
    val canChangeTrigger get() = unsupported?.startsWith(UnsupportedDirective) != true &&
        (position != BookPosition.Outlet || rules.outlet.isNotBlank())

    val placement get() = buildList {
        when (position) {
            BookPosition.Default -> Unit
            BookPosition.AtDepth -> add("深度 ${rules.depth} · ${rules.role.label}")
            BookPosition.Outlet -> add("插槽 · ${rules.outlet}")
            else -> add(position.label)
        }
        if (insertionOrder != null) add("顺序 " + insertionOrder.toString().removeSuffix(".0"))
    }.joinToString(" · ")

    val trigger get() = when {
        unsupported != null -> unsupported
        constant -> "常驻"
        rules.aiCondition != null -> "AI 条件 · ${rules.aiCondition}"
        keys.isEmpty() -> "关键词"
        else -> buildString {
            append(when {
                keys.all(::pattern) -> "正则"
                rules.whole -> "整词"
                else -> "关键词"
            })
            append("「${keys.joinToString("、")}」")
            if (secondaryKeys.isNotEmpty()) append(" · ${condition.label}「${secondaryKeys.joinToString("、")}」")
            if (scanDepth != null) append(" · 扫描 $scanDepth 条")
        }
    }

    private fun pattern(key: String) = rules.regex ?: isPattern(key)
    private val allKeys by lazy { keys + secondaryKeys }
    private val hasMacros by lazy { allKeys.any { "{{" in it } }
    private val compiled by lazy { Matcher { it } }
    val invalidKey get() = if (constant) null else compiled.invalidKey

    // 导入时按字面量校验宏，扫描时只为含宏的条目按本轮会话重新编译。
    fun matcher(expand: (String) -> String) = if (hasMacros) Matcher(expand) else compiled

    inner class Matcher(expand: (String) -> String) {
        private val expressions = allKeys.filter(::pattern).associateWith { key ->
            val source = macroToken.replace(key) {
                val value = expand(it.value)
                if (value.isEmpty()) "(?!)" else Regex.escape(value)
            }
            Expression(source, !caseSensitive).regex
        }
        private val words = allKeys.filter { "{{" in it && it !in expressions }.associateWith(expand)
        val invalidKey get() = expressions.entries.firstOrNull { it.value == null }?.key

        fun containsKey(message: String, key: String): Boolean {
            if (key in expressions) return expressions[key]?.matchesSomewhere(message) == true
            return containsWord(message, words[key] ?: key)
        }
    }

    private fun containsWord(message: String, key: String): Boolean {
        if (key.isEmpty()) return false
        if (!rules.whole) return message.contains(key, ignoreCase = !caseSensitive)
        fun boundary(i: Int) = message.getOrNull(i)?.let { !it.isLetterOrDigit() && it != '_' } ?: true
        var i = message.indexOf(key, ignoreCase = !caseSensitive)
        while (i >= 0) {
            if (boundary(i - 1) && boundary(i + key.length)) return true
            i = message.indexOf(key, i + 1, ignoreCase = !caseSensitive)
        }
        return false
    }
}
