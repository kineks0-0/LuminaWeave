package io.github.kineks0_0.luminaweave.domain.llm

import io.kotensor.core.BPETokenizer

internal class TextTokenizer(resource: TokenResource, json: String) {
    private val bpe = BPETokenizer.fromJson(json)
    private val deepSeek = when (resource) {
        TokenResource.DeepSeekV3, TokenResource.DeepSeekR1, TokenResource.DeepSeekV4 -> true
        else -> false
    }

    private val added by lazy {
        Regex(bpe.addedTokens.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })
    }

    fun count(text: String): Int {
        if (!deepSeek) return bpe.encode(text, addSpecialTokens = false).size
        if ('<' !in text && '｜' !in text || bpe.addedTokens.isEmpty()) return split(text, 0)
        var total = 0
        var start = 0
        for (match in added.findAll(text)) {
            total += split(text.substring(start, match.range.first), 0) + 1
            start = match.range.last + 1
        }
        return total + split(text.substring(start), 0)
    }

    // Kotensor 1.2 仅读取首个 Split。DeepSeek 的三个 Isolated 规则依次作用于每个片段。
    private fun split(text: String, step: Int): Int {
        if (text.isEmpty()) return 0
        if (step == rules.size) return bpe.encode(text, addSpecialTokens = false).size
        val matcher = rules[step].matcher(text)
        var start = 0
        var total = 0
        while (matcher.find()) {
            if (start < matcher.start()) total += split(text.substring(start, matcher.start()), step + 1)
            total += split(matcher.group(), step + 1)
            start = matcher.end()
        }
        if (start < text.length) total += split(text.substring(start), step + 1)
        return total
    }

    private companion object {
        val rules = listOf(
            """\p{N}{1,3}""",
            """[一-龥぀-ゟ゠-ヿ]+""",
            """[!"#$%&'()*+,\-./:;<=>?@\[\\\]^_`{|}~][A-Za-z]+|[^\r\n\p{L}\p{P}\p{S}]?[\p{L}\p{M}]+| ?[\p{P}\p{S}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+"""
        ).map { it.toPattern() }
    }
}
