package io.github.kineks0_0.luminaweave.domain.regex

import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.signature
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal enum class ScriptSource(val label: String) {
    Global("全局"), Character("角色"), Preset("预设")
}

internal data class ScriptOwner(val source: ScriptSource, val id: String) {
    companion object {
        val Global = ScriptOwner(ScriptSource.Global, "")
    }
}

internal enum class Target(val code: Int, val label: String) {
    User(1, "用户输入"), Reply(2, "角色回复"), Book(5, "世界书"), Thought(6, "思考内容")
}

private val literal = Regex("""^/(.*)/([a-zA-Z]*)$""", RegexOption.DOT_MATCHES_ALL)
private val replacement = Regex("""\{\{match\}\}|\$\$|\$&|\$(\d+)|\$<([^>]+)>""", RegexOption.IGNORE_CASE)
private val scriptBlock = Regex("""(?is)<script\b[^>]*>.*?</script\s*>""")
internal val macroToken = Regex("""\{\{[^{}]+\}\}""")
private val thought = Regex("""(<(think|thinking|thought)>)(.*?)(</\2>)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

internal fun isPattern(key: String) = literal.matches(key)

internal class Expression(source: String, ignoreCase: Boolean = false) {
    private val parsed = literal.matchEntire(source)
    private val flags = parsed?.groupValues?.get(2)
    private val pattern = parsed?.groupValues?.get(1) ?: source
    val unsupportedFlags = flags.orEmpty().filterNot { it in "gimsu" }
    val global = flags == null || 'g' in flags
    val regex = runCatching {
        require(unsupportedFlags.isEmpty())
        Regex(pattern, buildSet {
            if (flags?.contains('i') ?: ignoreCase) add(RegexOption.IGNORE_CASE)
            if (flags?.contains('m') == true) add(RegexOption.MULTILINE)
            if (flags?.contains('s') == true) add(RegexOption.DOT_MATCHES_ALL)
        })
    }.getOrNull()

    val supported by lazy {
        regex != null || (("(?<!" in pattern || "(?<=" in pattern) &&
            runCatching { jsMatches(pattern, flags ?: "g", "") }.isSuccess)
    }

    fun matches(text: String): Sequence<ScriptMatch> {
        if (regex == null) return if (supported) jsMatches(pattern, flags ?: "g", text).asSequence() else emptySequence()
        return regex.findAll(MatchInput(text)).map { match ->
            ScriptMatch(match.range.first, match.groupValues) { match.groups[it]?.value }
        }
    }
}

// 外部规则在每次预览和输入时都会运行，限制回溯读取次数。
private class MatchInput(private val value: String) : CharSequence by value {
    private var remaining = 250_000 + 20 * value.length
    override fun get(index: Int): Char {
        if (--remaining < 0) throw IllegalStateException("正则匹配超限")
        return value[index]
    }
    override fun toString() = value
}

internal fun Regex.matchesSomewhere(text: String) = runCatching { containsMatchIn(MatchInput(text)) }.getOrDefault(false)

internal data class RegexScript(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val find: String = "",
    val replace: String = "",
    val targets: List<Int> = listOf(Target.Reply.code),
    val enabled: Boolean = true,
    val markdownOnly: Boolean = false,
    val promptOnly: Boolean = false,
    val minDepth: Int? = null,
    val maxDepth: Int? = null,
    val trim: List<String> = emptyList(),
    val substitute: Int = 0,
    val runOnEdit: Boolean = true
) {
    // 只记录筛选后仍影响变换的字段。大段替换模板直接参与签名，避免逐条消息转义成 JSON。
    val displayKey by lazy {
        signature(replace, buildJsonArray {
            add(find)
            add(substitute)
            add(JsonArray(targets.map(::JsonPrimitive)))
            add(JsonArray(trim.map(::JsonPrimitive)))
        })
    }

    private val compiled by lazy { Expression(find) }
    private val scripts by lazy { scriptBlock.findAll(replace).map { it.range }.toList() }
    val error: String? by lazy {
        when {
            find.isBlank() -> "缺少查找表达式"
            compiled.unsupportedFlags.isNotEmpty() -> "暂不支持正则修饰符：${compiled.unsupportedFlags}"
            (substitute == 0 || !macroToken.containsMatchIn(find)) && !compiled.supported -> "无效的正则表达式：$find"
            targets.isEmpty() -> "缺少作用对象"
            Target.entries.none { it.code in targets } -> "暂不支持作用对象：${targets.joinToString("、")}"
            minDepth != null && maxDepth != null && maxDepth >= 0 && minDepth > maxDepth -> "最小深度超过最大深度"
            else -> null
        }
    }

    fun transform(text: String, expand: (String) -> String = { it }): String {
        if (text.isEmpty() || find.isEmpty()) return text
        val expression = when (substitute) {
            1 -> Expression(expand(find))
            2 -> Expression(macroToken.replace(find) { Regex.escape(expand(it.value)) })
            else -> compiled
        }
        return runCatching {
            val matches = expression.matches(text)
            buildString {
                var cursor = 0
                for (match in matches) {
                    append(text, cursor, match.start)
                    val result = replacement.replace(replace) { token ->
                        val value = when {
                            // 网页常用 $ 和 $$ 分别查询单个和全部元素，合并后会重复声明。
                            token.value == "$$" -> if (scripts.any { token.range.first in it }) "$$" else "$"
                            token.groupValues[1].isNotEmpty() ->
                                match.values.getOrNull(token.groupValues[1].toIntOrNull() ?: -1)
                            token.groupValues[2].isNotEmpty() -> match.named(token.groupValues[2])
                            else -> match.values.first()
                        }
                        trim.fold(value.orEmpty()) { str, item -> str.replace(expand(item), "") }
                    }
                    append(expand(result))
                    cursor = match.start + match.values.first().length
                    if (!expression.global) break
                }
                append(text, cursor, text.length)
            }
        }.getOrDefault(text)
    }
}

internal data class DisplayInput(
    val text: String, val rules: List<RegexScript>, val target: Target, val character: String, val user: String?
) {
    fun render() = rules.transformText(text, target) { expandNames(it, character, user) }
}

internal fun RegexScript.applies(target: Target, depth: Int?, display: Boolean): Boolean {
    if (!enabled || error != null || (markdownOnly != promptOnly && display != markdownOnly)) return false
    if (depth != null && (depth < (minDepth ?: 0) || depth > (maxDepth?.takeIf { it >= 0 } ?: Int.MAX_VALUE))) return false
    return target.code in targets || (target == Target.Reply && Target.Thought.code in targets)
}

internal fun List<RegexScript>.applyScripts(
    text: String, target: Target, depth: Int?, display: Boolean = false, expand: (String) -> String = { it }
): String = filter { it.applies(target, depth, display) }.transformText(text, target, expand)

private fun List<RegexScript>.transformText(text: String, target: Target, expand: (String) -> String): String {
    var result = text
    for (script in this) {
        if (target.code in script.targets) {
            result = script.transform(result, expand)
        } else {
            result = thought.replace(result) {
                it.groupValues[1] + script.transform(it.groupValues[3], expand) + it.groupValues[4]
            }
        }
    }
    return result
}
