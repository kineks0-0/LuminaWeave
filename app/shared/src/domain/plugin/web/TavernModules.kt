package io.github.kineks0_0.luminaweave.domain.plugin.web

// 脚本分流和 QuickJS 模块加载共用同一份依赖表。
private const val npmCdn = """https://(?:unpkg\.com/|(?:cdn|gcore|testingcf)\.jsdelivr\.net/npm/|esm\.sh/)"""
private val packageName = Regex("""(?:$npmCdn)?(jquery|zod|lodash(?:-es)?|js-yaml|yaml|json5|jsonrepair|fast-json-patch)(?:@[^/]+)?(?:/\+esm|/v4)?$""")
internal fun tavernModule(specifier: String): String? {
    val path = specifier.substringBefore('?').substringBefore('#')
    return when {
        path == "vue" || vueAddress.matches(specifier) -> "vue"
        path.endsWith("/mvu_zod.js") || path == "mvu_zod" -> "mvu_zod"
        path.contains("/MagVarUpdate/", true) || path.contains("/MagVarUpdate@", true) -> "mvu"
        else -> packageName.matchEntire(path)?.groupValues?.get(1)
    }
}

internal fun tavernModuleSource(module: String?): String? = when (module) {
    "jquery" -> "export default globalThis.jQuery; export const {jQuery,$}=globalThis"
    "zod" -> """
        export default globalThis.z
        export const {z,ZodError,object,string,number,array,boolean,record,enum:enumType,union,literal,coerce}=globalThis.z
        export {enumType as enum}
    """
    "mvu_zod" -> "export const registerMvuSchema = globalThis.registerMvuSchema; export default registerMvuSchema"
    "mvu" -> "export default globalThis.Mvu"
    "lodash", "lodash-es" -> """
        export default globalThis._
        export const {get,set,has,unset,merge,mergeWith,cloneDeep,isEqual,isPlainObject,clamp,debounce,
            pick,omit,keys,values,map,filter,find,groupBy,sortBy,uniq,flatten,random,sample,range,toPath} = globalThis._
    """
    "js-yaml" -> "export default globalThis.jsyaml; export const {load,dump}=globalThis.jsyaml"
    "yaml" -> "export default globalThis.YAML; export const {parse,stringify}=globalThis.YAML"
    "json5" -> "export default globalThis.JSON5; export const {parse,stringify}=globalThis.JSON5"
    "jsonrepair" -> "export const {jsonrepair}=globalThis.JSONRepair; export default jsonrepair"
    "fast-json-patch" -> "export default globalThis.jsonpatch; export const {applyPatch,applyOperation,compare,validate}=globalThis.jsonpatch"
    else -> null
}

internal const val TavernLibraryOrigin = "https://scripts.lumina.invalid/"
internal const val TavernVueUrl = "${TavernLibraryOrigin}Vue.js"

internal fun moduleDependency(module: String) = when (module) {
    "vue" -> WebDependency.Vue
    "jquery" -> WebDependency.JQuery
    "lodash", "lodash-es" -> WebDependency.Lodash
    "zod" -> WebDependency.Zod
    "yaml", "js-yaml", "json5", "jsonrepair" -> WebDependency.Yaml
    "fast-json-patch" -> WebDependency.Patch
    "mvu_zod", "mvu" -> WebDependency.Helper
    else -> null
}

private val moduleTag = Regex("""(<script\b[^>]*\btype\s*=\s*["']?(module|importmap)\b[^>]*>)([\s\S]*?)(</script\s*>)""", RegexOption.IGNORE_CASE)
private val vueAddress = Regex("""${npmCdn}vue@3(?:\.\d+){0,2}(?:/dist/vue\.esm-browser(?:\.prod)?\.js|/\+esm)?(?:\?[^"'\s]*)?""")
private val moduleSpecifier = Regex("""(\bfrom\s*|\bimport\s*\(?\s*)(["'])([^"'\s]+)\2""")

private val mapping = Regex("""("([^"]+)"\s*:\s*")([^"]+)""")

private fun String.localModule(dependencies: Set<WebDependency>): String {
    val name = tavernModule(this) ?: return this
    if (moduleDependency(name) !in dependencies) return this
    return if (name == "vue") TavernVueUrl else "${TavernLibraryOrigin}esm/$name"
}

internal fun String.localImports(dependencies: Set<WebDependency>, mapped: Set<String> = emptySet()): String =
    moduleSpecifier.replace(this) { match ->
        val (_, prefix, quote, name) = match.groupValues
        if (name in mapped) match.value else prefix + quote + name.localModule(dependencies) + quote
    }

// 仅改写模块引用，保留卡片自定义映射和正文。
internal fun String.localTavernPage(dependencies: Set<WebDependency>): String {
    if (dependencies.isEmpty() || !contains("script", true)) return this
    val mapped = mutableSetOf<String>()
    return moduleTag.replace(this) { tag ->
        val (_, start, type, body, end) = tag.groupValues
        val script = if (type.equals("module", true)) body.localImports(dependencies, mapped)
        else {
            mapping.replace(body) { entry ->
                val (_, prefix, alias, address) = entry.groupValues
                mapped.add(alias)
                prefix + address.localModule(dependencies)
            }
        }
        start + script + end
    }
}
