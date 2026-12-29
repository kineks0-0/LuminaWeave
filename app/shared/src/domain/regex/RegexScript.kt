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
private val anyTextPrefixes = listOf("""([\s\S]*)""", """([\s\S]*?)""")
private val replacement = Regex("""\{\{match\}\}|\$\$|\$&|\$(\d+)|\$<([^>]+)>""", RegexOption.IGNORE_CASE)
private val scriptBlock = Regex("""(?is)<script\b[^>]*>.*?</script\s*>""")
private const val fence = """(?:\\?`){3}"""
private val pageTag = Regex("""(?i)(?:\\?<!doctype\s+html[^>]*>\s*)?\\?<(/?)(html|head|body|style|div|section|main|article|details|table|form|button|canvas|script)\b[^>]*>""")
private val templatePart = Regex("""(?is)$fence([^\s`<]*)\s*(.*?)(?:$fence|(\z))|\\?<(script|style)\b[^>]*>.*?(?:\\?</\4\s*>|(\z))|${pageTag.pattern}""")
internal const val HtmlSlot = '\uFFFC'
internal val macroToken = Regex("""\{\{[^{}]+\}\}""")
private val thought = Regex("""(<(think|thinking|thought)>)(.*?)(</\2>)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

// 模板只折叠一次。模型直接输出的网页从起始标签或 HTML 围栏开始占一行。
internal fun String.foldStreamingHtml(completeOnly: Boolean = false, offsets: DisplayOffsets? = null): String {
    if ('<' !in this && '`' !in this) return this
    val result = StringBuilder()
    var cursor = 0
    var start = 0
    var root = ""
    var depth = 0
    var raw = false
    fun slot(end: Int, fenced: Boolean) {
        // 连续的样式、内容、脚本和酒馆网页识别结果共用一个位置。
        if (fenced || !raw || !substring(cursor, start).isBlank()) {
            result.append(this, cursor, start)
            offsets?.replace(result.length, end - start, 1)
            result.append(HtmlSlot)
        } else offsets?.replace(result.length, end - cursor, 0)
        raw = !fenced
        cursor = end
    }
    for (part in templatePart.findAll(this)) {
        // 不同正则可能分别插入起止标记，未闭合的模板留到整条消息替换后再折叠。
        if (completeOnly && (part.groups[3] != null || part.groups[5] != null)) break
        if (depth == 0) start = part.range.first
        val language = part.groups[1]?.value
        val tag = part.groups[7]?.value
        if (language != null) {
            if (!language.equals("html", true) && (language.isNotEmpty() || !pageTag.containsMatchIn(part.groupValues[2]))) continue
        } else if (tag != null) {
            val closing = part.groupValues[6].isNotEmpty()
            if (depth == 0) {
                if (closing) continue
                root = tag
            }
            if (tag.equals(root, true)) depth += if (closing) -1 else 1
        }
        if (depth == 0) slot(part.range.last + 1, language != null)
    }
    if (depth > 0 && !completeOnly) slot(length, false)
    return if (cursor == 0) this else result.append(this, cursor, length).toString()
}

internal fun isPattern(key: String) = literal.matches(key)

internal class Expression(source: String, ignoreCase: Boolean = false) {
    private val parsed = literal.matchEntire(source)
    private val flags = parsed?.groupValues?.get(2)
    private val pattern = parsed?.groupValues?.get(1) ?: source
    // 任意文本前缀能吸收起点到标记之间的全部字符，未命中时无需逐字符重试。
    // 分支、首组量词和反向引用可能改变此前提。
    private val fromCursor = anyTextPrefixes.any {
        pattern.startsWith(it) && pattern.length > it.length && pattern[it.length] !in "?*+{"
    } && '|' !in pattern && """\1""" !in pattern && """\G""" !in pattern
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
        val input = MatchInput(text)
        val matches = if (!fromCursor) regex.findAll(input) else generateSequence(regex.matchAt(input, 0)) { match ->
            val next = maxOf(match.range.first, match.range.last) + 1
            if (next <= input.length) regex.matchAt(input, next) else null
        }
        return matches.map { match ->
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
    val streaming by lazy {
        val preview = replace.foldStreamingHtml(completeOnly = true)
        if (preview === replace) this else copy(replace = preview)
    }
    val hasWebTemplate get() = streaming !== this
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

    fun transform(text: String, offsets: DisplayOffsets? = null, expand: (String) -> String = { it }): String {
        if (text.isEmpty() || find.isEmpty()) return text
        val expression = when (substitute) {
            1 -> Expression(expand(find))
            2 -> Expression(macroToken.replace(find) { Regex.escape(expand(it.value)) })
            else -> compiled
        }
        val checkpoint = offsets?.size ?: 0
        return runCatching {
            val matches = expression.matches(text).iterator()
            if (!matches.hasNext()) return text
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
                    val value = expand(result)
                    offsets?.replace(length, match.values.first(), value)
                    append(value)
                    cursor = match.start + match.values.first().length
                    if (!expression.global) break
                }
                append(text, cursor, text.length)
            }
        }.getOrElse {
            offsets?.restore(checkpoint)
            text
        }
    }
}

// 各次替换的起点都在上一步的输出中。按原顺序映射上一版原文的末尾，分开替换与追加。
internal class DisplayOffsets(val source: String) {
    private class Edit(val start: Int, val removed: Int, val added: Int)
    private val edits = mutableListOf<Edit>()
    val size get() = edits.size

    fun restore(size: Int) = edits.subList(size, edits.size).clear()

    // 规则可能匹配到新分片，再把末尾的捕获组原样放回。该段仍按原文进度播放。
    fun replace(start: Int, before: String, after: String) {
        if (before.length == after.length) return
        val suffix = before.commonSuffixWith(after).length
        replace(start, before.length - suffix, after.length - suffix)
    }

    fun replace(start: Int, removed: Int, added: Int) {
        if (removed != added) edits.add(Edit(start, removed, added))
    }

    fun position(offset: Int): Int {
        var end = offset
        for (edit in edits) if (end > edit.start) {
            end = maxOf(edit.start, end - edit.removed) + edit.added
        }
        return end
    }
}

internal data class DisplayInput(
    val text: String, val rules: List<RegexScript>, val target: Target, val character: String, val user: String?
) {
    fun render() = transform(false, null)

    fun stream(web: Boolean, offsets: DisplayOffsets? = null): String {
        val value = transform(web, offsets)
        return if (web) value.foldStreamingHtml(offsets = offsets) else value
    }

    private fun transform(web: Boolean, offsets: DisplayOffsets?) =
        rules.transformText(text, target, streaming = web, offsets = offsets) { expandNames(it, character, user) }
}

internal fun RegexScript.applies(target: Target, depth: Int?, display: Boolean): Boolean {
    if (!enabled || error != null || (markdownOnly != promptOnly && display != markdownOnly)) return false
    if (depth != null && (depth < (minDepth ?: 0) || depth > (maxDepth?.takeIf { it >= 0 } ?: Int.MAX_VALUE))) return false
    return target.code in targets || (target == Target.Reply && Target.Thought.code in targets)
}

internal fun List<RegexScript>.applyScripts(
    text: String, target: Target, depth: Int?, display: Boolean = false, expand: (String) -> String = { it }
): String = filter { it.applies(target, depth, display) }.transformText(text, target, expand = expand)

// 同一条消息参与多次记忆来源校验。深度改变后，仅当实际生效的规则相同才复用。
internal class PromptFilter {
    private class Result(val text: String, val target: Target, val rules: List<RegexScript>, val output: String)
    @Volatile private var last: Result? = null

    fun apply(text: String, target: Target, depth: Int, scripts: List<RegexScript>, expand: (String) -> String): String {
        val rules = scripts.filter { it.applies(target, depth, display = false) }
        if (rules.isEmpty()) return text
        val saved = last
        if (saved != null && saved.target == target && saved.text == text && saved.rules == rules) return saved.output

        var dynamic = false
        val result = rules.transformText(text, target) {
            if ("{{" !in it) it else {
                // 角色名和变量也可能来自捕获组，不能只检查替换模板。
                dynamic = true
                expand(it)
            }
        }
        if (!dynamic && result.length <= text.length) last = Result(text, target, rules, result)
        return result
    }
}

private fun List<RegexScript>.transformText(
    text: String, target: Target, streaming: Boolean = false, offsets: DisplayOffsets? = null, expand: (String) -> String
): String {
    var result = text
    for (rule in this) {
        val script = if (streaming) rule.streaming else rule
        if (target.code in script.targets) {
            result = script.transform(result, offsets, expand)
        } else {
            var shift = 0
            result = thought.replace(result) {
                val content = it.groupValues[3]
                val value = script.transform(content, expand = expand)
                offsets?.replace(it.range.first + shift + it.groupValues[1].length, content, value)
                shift += value.length - content.length
                it.groupValues[1] + value + it.groupValues[4]
            }
        }
    }
    return result
}
