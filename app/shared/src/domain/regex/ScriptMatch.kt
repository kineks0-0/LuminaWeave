package io.github.kineks0_0.luminaweave.domain.regex

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

internal class ScriptMatch(
    val start: Int, val values: List<String>, val named: (String) -> String?
)

/** JVM 和部分 Android 版本不接受变长后行断言。只对这类表达式用 JS 定位，替换仍走同一套规则。 */
internal fun jsMatches(pattern: String, flags: String, text: String): List<ScriptMatch> = runBlocking {
    val js = QuickJs.create(Dispatchers.Unconfined)
    try {
        js.evaluationTimeoutMillis = 200
        js.memoryLimit = 16L * 1024 * 1024
        js.function("subject") { text }
        val result = js.evaluate<String>("""
            const re = new RegExp(${JsonPrimitive(pattern)}, ${JsonPrimitive(flags)});
            const text = subject(), matches = [];
            let m;
            while ((m = re.exec(text))) {
                matches.push([m.index, Array.from(m), m.groups || {}]);
                if (!re.global) break;
                if (!m[0]) re.lastIndex++;
            }
            JSON.stringify(matches)
        """.trimIndent())
        Json.parseToJsonElement(result).jsonArray.map { item ->
            val row = item.jsonArray
            val groups = row[2].jsonObject
            ScriptMatch(row[0].jsonPrimitive.int, row[1].jsonArray.map { it.jsonPrimitive.contentOrNull.orEmpty() }) {
                groups[it]?.jsonPrimitive?.contentOrNull
            }
        }
    } finally {
        js.close()
    }
}
