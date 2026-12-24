package io.github.kineks0_0.luminaweave.plugins

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*

/** 原生回放只加载内置解析器，消息原文以数据传入。脚本会话和网页复用同一份解析器。 */
class MvuSyntax private constructor() {
    companion object {
        fun hasUpdates(text: String) = hasCommands.containsMatchIn(text)

        private fun resource(path: String) =
            requireNotNull(MvuSyntax::class.java.getResourceAsStream(path)) { path }.bufferedReader().use { it.readText() }

        val lodash by lazy { resource("/META-INF/resources/webjars/lodash/4.18.1/lodash.min.js") }

        private val parser by lazy {
            listOf(
                "/META-INF/resources/webjars/js-yaml/4.3.3/dist/js-yaml.min.js",
                "/META-INF/resources/webjars/json5/2.2.3/dist/index.min.js",
                "/META-INF/resources/webjars/jsonrepair/3.14.0/lib/umd/jsonrepair.min.js",
                "/mvu/syntax.js"
            ).joinToString("\n;\n", transform = ::resource)
        }

        private val operations by lazy {
            resource("/mvu/operations.js") + """
                ;function loadMvuMath() {
                    const module = {exports:{}}, exports = module.exports;
                    ${resource("/META-INF/resources/webjars/mathjs/12.4.2/lib/browser/math.js")}
                    return module.exports;
                }
            """
        }

        val library by lazy { "$parser\n;$operations" }

        suspend fun <T> use(block: suspend MvuSyntax.() -> T): T {
            val parser = MvuSyntax()
            return try { parser.block() } finally { parser.engine?.close() }
        }
    }

    private var engine: QuickJs? = null
    private var input = ""
    private var loaded = false

    private suspend fun call(expression: String, source: String, execute: Boolean = false): JsonElement {
        val js = engine ?: QuickJs.create(Dispatchers.Default).also {
            engine = it
            it.memoryLimit = 64L * 1024 * 1024
            it.evaluationTimeoutMillis = 2000
            it.function("readInput") { input }
            it.evaluate<Any?>("$parser\n;void 0")
        }
        if (execute && !loaded) {
            js.evaluate<Any?>("$lodash\n;$operations\n;void 0")
            loaded = true
        }
        input = source
        return Json.parseToJsonElement(js.evaluate<String>("JSON.stringify($expression)"))
    }

    suspend fun blocks(source: String): List<String> {
        if (!hasUpdates(source)) return emptyList()
        return call("MvuSyntax.blocks(readInput())", source).jsonArray.map { it.jsonPrimitive.content }
    }

    internal suspend fun initial(data: JsonObject) =
        call("MvuSyntax.initial(JSON.parse(readInput()))", data.toString(), execute = true).jsonObject
    internal suspend fun execute(source: String) =
        call("MvuOperations.execute(JSON.parse(readInput()))", source, execute = true).jsonObject
    suspend fun payload(source: String) = call("MvuSyntax.payload(readInput())", source)
}

private val hasCommands = Regex("""<\s*(?:update(?:variable)?|variableupdate|json_?patch)\b|_\.\w+\s*\(""", RegexOption.IGNORE_CASE)
