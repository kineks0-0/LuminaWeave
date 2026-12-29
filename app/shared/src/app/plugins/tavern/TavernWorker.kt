package io.github.kineks0_0.luminaweave.app.plugins.tavern

import com.dokar.quickjs.ModuleContent
import com.dokar.quickjs.ModuleImportType
import com.dokar.quickjs.ModuleLoader
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.web.tavernModule
import io.github.kineks0_0.luminaweave.domain.plugin.web.tavernModuleSource
import io.github.kineks0_0.luminaweave.plugins.MvuSyntax
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun webLibrary(file: String) = requireNotNull(
    TavernWorker::class.java.getResourceAsStream("/META-INF/resources/webjars/$file")
).bufferedReader().use { it.readText() }

internal val lodashLibrary get() = MvuSyntax.lodash
internal val yamlLibrary get() = MvuSyntax.library
internal val patchLibrary by lazy { webLibrary("fast-json-patch/3.1.2/dist/fast-json-patch.min.js") }
internal val tavernLibraries by lazy { listOf(lodashLibrary, yamlLibrary, patchLibrary) }

// 来源只在宿主和脚本运行环境间传递。脚本枚举或序列化消息时仍只看到 role 和 content。
internal const val prepareTavernMessages = """
    async (request, emit) => {
        const origin = Symbol()
        const originals = new Map()
        for (const row of request.messages) {
            if (row._lwOrigin === undefined) continue
            originals.set(row._lwOrigin, row)
            row[origin] = row._lwOrigin
            delete row._lwOrigin
        }
        await emit('chat_completion_settings_ready', request)
        const kept = new Set(request.messages)
        return JSON.stringify(request.messages.map(row => {
            const original = originals.get(row[origin])
            const copy = original !== row && kept.has(original)
            return {...row, _lwOrigin: copy ? undefined : row[origin]}
        }))
    }
"""

/** 将 WebJar 中的 Zod CJS 模块装配为同步脚本，供离线 WebView 挂载 window.z / window.Zod。 */
internal val zodWebLibrary by lazy {
    val req = Regex("""require\(["']([^"']+)["']\)""")
    val loaded = linkedMapOf<String, String>()
    val queue = ArrayDeque<String>()
    queue.add("index.cjs")
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (current in loaded) continue
        val body = webLibrary("zod/4.6.7/$current")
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
private fun resolveModule(name: String): String? {
    if (zodFile.matches(name)) return webLibrary("zod/4.6.7/" + name.removePrefix("zod/"))
    return when (val module = tavernModule(name)) {
        "zod" -> "export * from 'zod/index.js'; export {default} from 'zod/index.js'"
        else -> tavernModuleSource(module)
    }
}

internal class TavernWorker(private val label: String, private val onError: (String) -> Unit = {}) {
    val loadErrors = mutableListOf<String>()
    private val js = QuickJs.create(Dispatchers.Default, ModuleLoader { name, type ->
        if (type == ModuleImportType.Js) resolveModule(name)?.let { ModuleContent.Source(it) } else null
    })
    private var input = ""
    private var clicking = false
    private var allowAutomaticRequests = false

    init {
        js.memoryLimit = 64L * 1024 * 1024
        js.evaluationTimeoutMillis = 2000
        js.function("canRequestModel") { clicking || allowAutomaticRequests }
        js.function("readSnapshot") { input }
        js.function("pluginConsole") { args ->
            val level = args[0].toString()
            val line = args[1].toString()
            if (level == "ERROR") onError(line)
            PluginLog.write(label, line, level)
            null
        }
    }

    private suspend fun evaluate(code: String, file: String = "tavern.js", module: Boolean = false) =
        withTimeout(4000) { js.evaluate<Any?>(code, filename = file, asModule = module) }

    suspend fun start(plugin: PluginPackage, scripts: List<TavernScript>, snapshot: String, allowRequests: Boolean = false) {
        allowAutomaticRequests = allowRequests
        input = snapshot
        for ((index, lib) in tavernLibraries.withIndex()) evaluate("$lib\n;void 0", "lib$index.js")
        evaluate("""
            globalThis.window = globalThis.parent = globalThis;
            const output = level => (...args) => pluginConsole(level, args.map(String).join(" "));
            globalThis.console = {log:output("INFO"), info:output("INFO"), debug:output("DEBUG"),
                warn:output("WARN"), error:output("ERROR")};
            const ready = [], domReady = [], actions = [];
            let loaded = false;
            globalThis.addEventListener = (name, fn, options) => {
                if (name === 'DOMContentLoaded' && !globalThis.updateSnapshot) domReady.push(fn);
                else if (name === 'DOMContentLoaded' || name === 'load' || options?.once) eventOnce(name, fn);
                else eventOn(name, fn);
            };
            globalThis.removeEventListener = (name, fn) => eventRemoveListener(name, fn);
            globalThis.$ = globalThis.jQuery = fn => {
                if (typeof fn !== "function") return;
                if (loaded) return Promise.resolve().then(fn);
                ready.push(fn);
            };
            const host = {onTavernPages(){}, onTavernRuntime(boot) {
                globalThis.updateSnapshot = boot(JSON.parse(readSnapshot()), null, action => actions.push(action))
            }};
            (() => {
                ${plugin.script}
            })();
            if (typeof updateSnapshot !== "function") throw Error("适配包缺少会话入口");
            const dispatchLocal = updateSnapshot.emit ?? eventEmit;
            updateSnapshot.enableRelay?.();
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
                evaluate("ready.length = 0; globalThis.eventClearAll?.(); void 0")
                val reason = "${script.name} · ${e.message?.lineSequence()?.firstOrNull() ?: "脚本加载失败"}"
                loadErrors.add(reason)
                PluginLog.write(label, reason, "ERROR")
            }
        }
        flushReady()
        val startup = """
            (async () => {
                loaded = true;
                await updateSnapshot.activate();
                for (const fn of domReady.splice(0)) await fn();
                await dispatchLocal('DOMContentLoaded');
                await dispatchLocal('load');
            })()
        """.trimIndent()
        evaluate(if (allowAutomaticRequests) "void $startup" else startup)
        input = ""
    }

    private suspend fun flushReady() {
        if (allowAutomaticRequests) evaluate("while (ready.length) void ready.shift()()")
        else evaluate("(async()=>{while (ready.length) await ready.shift()()})()")
    }

    suspend fun update(snapshot: String) {
        input = snapshot
        val update = "updateSnapshot(JSON.parse(readSnapshot()))"
        evaluate(if (allowAutomaticRequests) "void $update" else update)
        input = ""
    }

    suspend fun event(name: String, args: JsonArray = JsonArray(emptyList())) {
        // 事件可能等待模型，先让宿主取走请求，再由 reply 恢复回调。
        val dispatch = "dispatchLocal(${JsonPrimitive(name)}, ...$args)"
        evaluate(if (allowAutomaticRequests && name != "pagehide") "void $dispatch" else dispatch)
    }

    // 按钮回调可以等待模型。只运行当前微任务，后续由 reply 恢复 Promise。
    suspend fun click(name: String) {
        clicking = true
        try {
            evaluate("void dispatchLocal(${JsonPrimitive(name)})")
        } finally {
            clicking = false
        }
    }

    suspend fun reply(message: JsonObject) {
        input = message.toString()
        try {
            evaluate("void updateSnapshot.reply(JSON.parse(readSnapshot()))")
        } finally {
            input = ""
        }
    }

    suspend fun prepareRequest(payload: JsonObject): JsonArray {
        input = payload.toString()
        return try {
            val result = evaluate("await ($prepareTavernMessages)(JSON.parse(readSnapshot()), dispatchLocal)")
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
