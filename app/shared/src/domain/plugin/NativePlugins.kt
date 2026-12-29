package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.plugins.*
import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

internal expect val openUI: MarkdownBlockPlugin?

internal val nativePlugins = listOfNotNull<NativePlugin>(IllustrationPlugin, RoleShelf, Galgame, MvuPlugin, LongTermMemory, openUI).let { entries ->
    entries.associateBy { it.id }.also { require(it.size == entries.size) { "原生插件 ID 重复" } }
}
internal val requirements = nativePlugins.mapValues { it.value.required } +
    (TavernCompatibility.id to setOf(MvuPlugin.id))
internal val nativeOrder = dependencyOrder(requirements)

internal fun dependencyOrder(graph: Map<String, Set<String>>): List<String> {
    val result = linkedSetOf<String>()
    val visiting = mutableSetOf<String>()
    fun visit(id: String) {
        if (id in result) return
        require(visiting.add(id)) { "插件循环依赖 $id" }
        requireNotNull(graph[id]) { "缺少插件 $id" }.forEach(::visit)
        visiting.remove(id)
        result.add(id)
    }
    graph.keys.forEach(::visit)
    return result.toList()
}

// 复用原有开关、会话选择和备份格式，原生入口只来自构建时登记的模块。
internal fun NativePlugin.asPackage(): PluginPackage {
    val manifest = buildJsonObject {
        put("id", id)
        put("name", name)
        put("version", "2.0.0")
        put("sdk", 1)
        put("scope", if (this@asPackage is HomePlugin) "application" else "session")
        putJsonObject("views") {
            if (this@asPackage is HomePlugin) put("home", name)
            if (this@asPackage is ChatPlugin) {
                put("reply", replyTitle)
                put("chat", chatTitle)
            }
        }
        if (this@asPackage is ChatPlugin && scene.isNotEmpty()) putJsonObject("prompt") { put("scene", scene) }
        putJsonArray("declarations") {
            fun declare(key: String) = addJsonObject {
                put("name", key)
                put("purpose", PluginPermissions.getValue(key))
            }
            if (this@asPackage is HomePlugin) declare(ReadRoles) else declare(ReadMessage)
            if (canGenerateSummaries) declare(GenerateSummaries)
            if (canReadMemory) declare(ReadMemory)
            if (this@asPackage === IllustrationPlugin) {
                declare(ReplyEvents)
                declare(ComposePrompt)
                declare(RequestModel)
                declare(GenerateImage)
            }
            if (this@asPackage is MarkdownBlockPlugin) {
                declare(RequestModel)
                declare(FillDraft)
                declare(ComposePrompt)
                declare(WriteExtension)
            }
            if (this@asPackage is ChatPlugin) declare(FillDraft)
            if (this@asPackage is ChatPlugin || this@asPackage is OutputPlugin) declare(ComposePrompt)
            if (this@asPackage is OutputPlugin) {
                declare(WriteExtension)
                declare(RequestModel)
            }
        }
    }
    return PluginPackage(manifest.toString(), "", enabled = this === LongTermMemory, native = this)
}
