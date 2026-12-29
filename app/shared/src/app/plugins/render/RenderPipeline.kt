package io.github.kineks0_0.luminaweave.app.plugins.render

import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.RenderNodeDeclaration
import io.github.kineks0_0.luminaweave.domain.signature
import io.github.kineks0_0.luminaweave.sdk.RenderCachePolicy
import io.github.kineks0_0.luminaweave.sdk.RenderContext
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import io.github.kineks0_0.luminaweave.ui.render.RenderCache
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.time.TimeSource

internal suspend fun PluginPackage.validateRenderNodes() {
    val registered = runScript("渲染节点", "JSON.stringify([...renderNodes.keys()])")
    require(Json.decodeFromString<Set<String>>(registered) == renderNodes.map { it.id }.toSet()) {
        "注册的渲染节点与插件清单不一致。"
    }
}

private suspend fun PluginPackage.renderScriptNode(id: String, input: String, context: RenderContext): String? {
    val output = runScript("渲染 · $id", """
        const callback = renderNodes.get(renderId())
        const value = await callback(renderInput(), JSON.parse(renderContext()))
        if (value != null && typeof value !== "string") throw Error("渲染节点需要返回字符串或 null")
        JSON.stringify(value ?? null)
    """) {
        function("renderId") { id }
        function("renderInput") { input }
        function("renderContext") {
            buildJsonObject {
                put("chatId", context.chatId)
                put("branchId", context.branchId)
                put("messageId", context.messageId)
                put("revision", context.revision)
                put("fromUser", context.fromUser)
                put("pageIndex", context.pageIndex)
            }.toString()
        }
    }
    return Json.parseToJsonElement(output).jsonPrimitive.contentOrNull
}

internal class RenderPipeline(plugins: List<PluginPackage>, frontend: PluginPackage? = null) {
    private class Step(val owner: PluginPackage, val node: RenderNodeDeclaration) {
        val render: suspend (String, RenderContext) -> String? = node.native?.render ?: { input, context ->
            owner.renderScriptNode(node.id, input, context)
        }
        val key = "node/${owner.id}/${node.id}"
        val version by lazy {
            signature(owner.script, buildJsonArray {
                add(owner.manifest)
                add(node.id)
                add(node.version)
                add(node.stage.name)
                add(node.priority)
                add(node.incremental)
            })
        }
    }

    private val steps = (plugins + listOfNotNull(frontend)).flatMap { plugin ->
        plugin.renderNodes.map { Step(plugin, it) }
    }.sortedWith(compareBy({ it.node.priority }, { it.key }))

    val profile by lazy { steps.filterNot { it.owner.tavernPages }.joinToString("/") { it.version } }

    // 网页节点已在其所属插件的常驻运行时执行，收到结果后只调度后续增量节点。
    private val publisher = steps.indexOfFirst { it.owner.browserNode === it.node }
    private val lastStatic = steps.indexOfLast { it.node.stage == RenderPoint.AfterParse && !it.node.incremental }
    val hasIncrementalConsumers = publisher >= 0 && steps.drop(publisher + 1).any { it.node.incremental }

    suspend fun render(
        point: RenderPoint, input: String, chat: Int, branch: Int, message: ChatMessage,
        cache: RenderCache, page: Int? = null, incremental: Boolean = false, deferUpdates: Boolean = false
    ): String {
        val context = RenderContext(chat, branch, message.id, message.contentRevision, message.fromUser, page)
        var value = input
        for ((index, step) in steps.withIndex()) {
            if (index == publisher || incremental && index < publisher) continue
            val node = step.node
            if (node.stage != point || incremental && !node.incremental) continue
            if (deferUpdates && index > publisher && index > lastStatic && value == input) continue
            val before = value
            suspend fun run() = withContext(Dispatchers.Default) {
                withTimeoutOrNull(2_000) { step.render(before, context) ?: before }
                    ?: error("渲染节点超时")
            }
            try {
                if (node.cache == RenderCachePolicy.None || incremental) {
                    value = run()
                    continue
                }
                val stage = "${step.key}/$branch/${page ?: "text"}"
                val key = withContext(Dispatchers.Default) {
                    signature(before, buildJsonArray {
                        add(step.version)
                        add(stage)
                        add(chat)
                        add(message.id)
                        add(message.contentRevision)
                        add(message.fromUser)
                    })
                }
                value = cache.nodes.load(key) {
                    val start = TimeSource.Monotonic.markNow()
                    val store = cache.store.takeIf { node.cache == RenderCachePolicy.Persistent }
                    val saved = store?.cached(chat, message.id, stage, key)
                    val output = saved ?: run().also { store?.save(chat, message, stage, key, it) }
                    cache.nodes.store(key, output, start.elapsedNow().inWholeNanoseconds, saved != null)
                    output
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                PluginLog.write(step.key, e.message ?: "渲染节点执行失败", "ERROR")
            }
        }
        return value
    }
}
