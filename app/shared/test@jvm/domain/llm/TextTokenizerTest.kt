package io.github.kineks0_0.luminaweave.domain.llm

import kotlin.test.Test
import kotlin.test.assertEquals

class TextTokenizerTest {
    @Test
    fun countsBodyWithoutTemplateOrTruncation() {
        val json = """{"model":{"type":"BPE","vocab":{"a":0,"b":1,"ab":2},"merges":["a b"]}}"""
        val tokenizer = TextTokenizer(TokenResource.Cl100k, json)
        assertEquals(0, tokenizer.count(""))
        assertEquals(2, tokenizer.count("aba"))
        assertEquals(2048, tokenizer.count("ab".repeat(2048)))
    }

    @Test
    fun isolatesDeepSeekPunctuationAndPreservesAddedTokens() {
        val json = """{
            "added_tokens":[{"content":"<test>","id":3,"special":true}],
            "pre_tokenizer":{"type":"Split","pattern":{"Regex":"\\p{N}{1,3}"}},
            "model":{"type":"BPE","vocab":{"a":0,"!":1,"a!":2},"merges":["a !"]}
        }"""
        val tokenizer = TextTokenizer(TokenResource.DeepSeekV4, json)
        assertEquals(2, tokenizer.count("a!"))
        assertEquals(3, tokenizer.count("a<test>!"))
    }
}
