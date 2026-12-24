package io.github.kineks0_0.luminaweave.app.plugins

import com.dokar.quickjs.ModuleContent
import com.dokar.quickjs.ModuleImportType
import com.dokar.quickjs.ModuleLoader
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernScript
import io.github.kineks0_0.luminaweave.plugins.MvuSyntax
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun webLibrary(file: String) = requireNotNull(
    TavernWorker::class.java.getResourceAsStream("/META-INF/resources/webjars/$file")
).bufferedReader().use { it.readText() }

internal val lodashLibrary get() = MvuSyntax.lodash
internal val yamlLibrary get() = MvuSyntax.library
internal val patchLibrary by lazy { webLibrary("fast-json-patch/3.1.1/dist/fast-json-patch.min.js") }
internal val tavernLibraries by lazy { listOf(lodashLibrary, yamlLibrary, patchLibrary) }

/** 将 WebJar 中的 Zod CJS 模块装配为同步脚本，供离线 WebView 挂载 window.z / window.Zod。 */
internal val zodWebLibrary by lazy {
    val req = Regex("""require\(["']([^"']+)["']\)""")
    val loaded = linkedMapOf<String, String>()
    val queue = ArrayDeque<String>()
    queue.add("index.cjs")
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (current in loaded) continue
        val body = webLibrary("zod/4.6.5/$current")
        loaded[current] = body
        val dir = current.substringBeforeLast('/', "")
        for (match in req.findAll(body)) {
            val raw = match.groupValues[1]
            if (!raw.startsWith(".")) continue
            val parts = ArrayList<String>()
            for (seg in (if (dir.isEmpty()) raw else "$dir/$raw").split('/')) {
                if (seg.isEmpty() || seg == ".") continue
                if (seg == "..") parts.removeLastOrNull() else parts.add(seg)
            }
            val target = parts.joinToString("/").let { if (it.endsWith(".cjs")) it else "$it.cjs" }
            if (target !in loaded) queue.add(target)
        }
    }
    buildString {
        append("(function(){const m={")
        for ((name, body) in loaded) {
            append('"').append(name).append("\":function(exports,require,module){\n")
            append(body).append("\n},")
        }
        append("""};const c={};function load(id){if(c[id])return c[id].exports;const mod=c[id]={exports:{}};const dir=id.includes("/")?id.slice(0,id.lastIndexOf("/")):"";m[id](mod.exports,r=>{const p=(dir?dir+"/"+r:r).split("/"),o=[];for(const s of p){if(!s||s===".")continue;if(s==="..")o.pop();else o.push(s);}let k=o.join("/");if(!k.endsWith(".cjs"))k+=".cjs";return load(k);},mod);return mod.exports;}const z=load("index.cjs");globalThis.z=globalThis.Zod=z;})();""")
    }
}

private val zodFile = Regex("""zod/(?:[\w-]+/)*[\w-]+\.js""")
private val zodScript = Regex("""\bz\s*\.|\bwindow\.z\b|\bzod\b|mvu_zod\.js|registerMvuSchema|registerVariableSchema""", RegexOption.IGNORE_CASE)

/** 每个会话独享模块、事件和全局变量。QuickJS 只能导入随应用提供的依赖。 */
private fun resolveModule(name: String): String? = when {
    name == "zod" || name == "zod/v4" || "/zod@" in name || "/zod/" in name || name.substringBefore('?').endsWith("/zod") ->
        "export * from 'zod/index.js'; export {default} from 'zod/index.js'"
    zodFile.matches(name) -> webLibrary("zod/4.6.5/" + name.removePrefix("zod/"))
    name.substringBefore('?').endsWith("/mvu_zod.js") || name == "mvu_zod" ->
        "export const registerMvuSchema = globalThis.registerMvuSchema; export default registerMvuSchema"
    name == "lodash" || "/lodash@" in name || name.endsWith("/lodash") -> "export default globalThis._"
    name == "js-yaml" || "/js-yaml@" in name || name.endsWith("/js-yaml") -> "export default globalThis.jsyaml; export const {load,dump}=globalThis.jsyaml"
    name == "yaml" || "/yaml@" in name || name.substringBefore('?').endsWith("/yaml") -> "export default globalThis.YAML; export const {parse,stringify}=globalThis.YAML"
    name.contains("/MagVarUpdate/", true) || name.contains("/MagVarUpdate@", true) -> "export default globalThis.Mvu"
    else -> null
}

internal class TavernWorker(private val label: String) {
    private val js = QuickJs.create(Dispatchers.Default, ModuleLoader { name, type ->
        if (type == ModuleImportType.Js) resolveModule(name)?.let { ModuleContent.Source(it) } else null
    })
    private var input = ""

    init {
        js.memoryLimit = 64L * 1024 * 1024
        js.evaluationTimeoutMillis = 2000
        js.function("readSnapshot") { input }
        js.function("pluginConsole") { args ->
            PluginLog.write(label, args[1].toString(), args[0].toString())
            null
        }
    }

    private suspend fun evaluate(code: String, file: String = "tavern.js", module: Boolean = false) =
        withTimeout(4000) { js.evaluate<Any?>(code, filename = file, asModule = module) }

    suspend fun start(plugin: PluginPackage, scripts: List<TavernScript>, snapshot: String) {
        input = snapshot
        for ((index, lib) in tavernLibraries.withIndex()) evaluate("$lib\n;void 0", "lib$index.js")
        evaluate("""
            globalThis.window = globalThis.parent = globalThis;
            const output = level => (...args) => pluginConsole(level, args.map(String).join(" "));
            globalThis.console = {log:output("INFO"), info:output("INFO"), debug:output("DEBUG"),
                warn:output("WARN"), error:output("ERROR")};
            const ready = [], domReady = [], actions = [];
            globalThis.addEventListener = (name, fn) => {
                if (name === 'DOMContentLoaded') domReady.push(fn);
                else eventOn(name, fn);
            };
            globalThis.removeEventListener = (name, fn) => eventRemoveListener(name, fn);
            globalThis.$ = globalThis.jQuery = fn => { if (typeof fn === "function") ready.push(fn) };
            const host = {onTavernPages(){}, onTavernRuntime(boot) {
                globalThis.updateSnapshot = boot(JSON.parse(readSnapshot()), null, action => actions.push(action))
            }};
            (() => {
                ${plugin.script}
            })();
            if (typeof updateSnapshot !== "function") throw Error("适配包缺少会话入口");
        """.trimIndent())
        if (scripts.any { zodScript.containsMatchIn(it.code) }) {
            evaluate("import * as zod from 'zod'; globalThis.z = globalThis.Zod = zod;", "zod.mjs", true)
        }
        for (script in scripts) {
            try {
                val id = JsonPrimitive(script.id)
                val name = JsonPrimitive(script.name)
                evaluate("globalThis.getScriptId=()=>$id; globalThis.getScriptName=()=>$name; void 0")
                evaluate(script.code, script.id + ".mjs", true)
                flushReady()
                PluginLog.write(label, "已加载 ${script.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write(label, "${script.name} · ${e.message?.lineSequence()?.firstOrNull()}", "ERROR")
            }
        }
        flushReady()
        evaluate("(async()=>{await updateSnapshot.activate(); for (const fn of domReady.splice(0)) await fn()})()")
        input = ""
    }

    private suspend fun flushReady() {
        evaluate("(async()=>{for (const fn of ready.splice(0)) await fn()})()")
    }

    suspend fun update(snapshot: String) {
        input = snapshot
        evaluate("updateSnapshot(JSON.parse(readSnapshot()))")
        input = ""
    }

    suspend fun event(name: String, args: JsonArray = JsonArray(emptyList())) {
        evaluate("eventEmit(${JsonPrimitive(name)}, ...$args)")
    }

    suspend fun prepareRequest(payload: JsonObject): JsonArray {
        input = payload.toString()
        return try {
            val result = evaluate("""
                await (async request => {
                    await eventEmit('chat_completion_settings_ready', request);
                    return JSON.stringify(request.messages);
                })(JSON.parse(readSnapshot()))
            """.trimIndent())
            Json.parseToJsonElement(result as String).jsonArray
        } finally {
            input = ""
        }
    }

    suspend fun validate(messages: JsonObject): Boolean {
        input = messages.toString()
        return try {
            evaluate("updateSnapshot.validate(JSON.parse(readSnapshot()))") == true
        } finally {
            input = ""
        }
    }

    suspend fun frames(): JsonObject {
        val frames = evaluate("JSON.stringify(updateSnapshot.frames())") as String
        return Json.parseToJsonElement(frames).jsonObject
    }

    suspend fun drain(): List<JsonObject> {
        val result = evaluate("JSON.stringify(actions.splice(0))") as String
        return Json.parseToJsonElement(result).jsonArray.map { it.jsonObject }
    }

    suspend fun close() {
        try {
            event("pagehide")
        } catch (_: Exception) {
            // 脚本初始化失败时也释放引擎。
        } finally {
            js.close()
        }
    }
}
