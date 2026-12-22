package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.plugin.BuiltInPluginDefaults
import io.github.kineks0_0.luminaweave.domain.plugin.nativePlugins
import io.github.kineks0_0.luminaweave.domain.plugin.asPackage
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.pluginScripts
import io.github.kineks0_0.luminaweave.platform.readLimited
import io.github.kineks0_0.luminaweave.resources.Res
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal suspend fun readBuiltInPlugins() = BuiltInPluginDefaults.map { (id, enabled) -> nativePlugins[id]?.asPackage() ?: bundled(id, enabled) }

internal suspend fun readTavernFrontend() = bundled(TavernCompatibility.id, false)

private fun manifestScripts(manifest: String): List<String> {
    val info = Json.parseToJsonElement(manifest).jsonObject
    val entry = (info["entry"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content.orEmpty()
    require(entry.isNotBlank()) { "插件清单缺少 entry。" }
    return info.pluginScripts(entry)
}

private suspend fun bundled(id: String, enabled: Boolean): PluginPackage {
    val path = "files/plugins/$id"
    val manifest = Res.readBytes("$path/manifest.json").decodeToString()
    val script = manifestScripts(manifest).map { name ->
        Res.readBytes("$path/$name").decodeToString()
    }.joinToString("\n")
    return PluginPackage(manifest, script, enabled).also { check(it.id == id && it.entry == "main.js") }
}

/** SDK 1 只读取包内的清单与根目录脚本，不把压缩包里的路径写入文件系统。 */
internal fun readPluginArchive(bytes: ByteArray): PluginPackage {
    var manifest: String? = null
    val scripts = linkedMapOf<String, String>()
    var remaining = 2 * 1024 * 1024
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val file = zip.nextEntry ?: break
            when {
                file.name == "manifest.json" && manifest == null ->
                    manifest = zip.readLimited(64 * 1024).decodeToString(throwOnInvalidSequence = true)
                file.name.endsWith(".js") && '/' !in file.name && file.name !in scripts -> {
                    val content = zip.readLimited(remaining)
                    remaining -= content.size
                    scripts[file.name] = content.decodeToString(throwOnInvalidSequence = true)
                }
                else -> throw IllegalArgumentException("插件包根目录只需 manifest.json 和声明的 JS 文件。")
            }
        }
    }
    val manifestText = requireNotNull(manifest) { "未找到 manifest.json。" }
    val ordered = manifestScripts(manifestText)
    require(scripts.isNotEmpty()) { "未找到 JS 入口脚本。" }
    require(scripts.keys == ordered.toSet()) { "清单中的脚本与包内文件不一致。" }
    val plugin = PluginPackage(manifestText, ordered.joinToString("\n") { scripts.getValue(it) })
    require(!plugin.builtIn || plugin.tavernPages) { "不能覆盖内置插件。" }
    return plugin
}
