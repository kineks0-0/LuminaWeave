package io.github.kineks0_0.luminaweave.app.plugins

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.domain.chat.MessageEdited
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** 每次调用独立执行。宿主只绑定本次操作允许访问的数据。 */
internal suspend fun PluginPackage.runScript(
    operation: String, call: String, context: PluginContext? = null, bind: QuickJs.() -> Unit = {}
): String = withContext(Dispatchers.Default) {
    val source = "$name · $operation"
    PluginLog.write(source, "开始执行")
    val js = QuickJs.create(Dispatchers.Default)
    try {
        js.memoryLimit = 16L * 1024 * 1024
        js.evaluationTimeoutMillis = 1000
        js.function("hasPluginPermission") { args -> (args.firstOrNull() as? String)?.let(::allows) == true }
        js.function("pluginConsole") { args ->
            PluginLog.write(source, args[1].toString(), args[0].toString())
            null
        }
        if (allows(ReadMemory)) js.function("readSessionTable") { args ->
            val options = Json.parseToJsonElement(args.single() as String).jsonObject
            context?.table(options)?.toString() ?: "null"
        }
        if (allows(ReadMessage)) js.function("readSessionMessages") { args ->
            val options = Json.parseToJsonElement(args.single() as String).jsonObject
            context?.read(options)?.toString() ?: "[]"
        }
        js.bind()
        withTimeoutOrNull(2000) {
            js.evaluate<String>("""
                const outputLog = level => (...args) => pluginConsole(level, args.map(String).join(" "))
                globalThis.console = {
                    log: outputLog("INFO"), info: outputLog("INFO"), debug: outputLog("DEBUG"),
                    warn: outputLog("WARN"), error: outputLog("ERROR")
                }
                let edited, session, activate, render, compose, result, pages, replyCompleted, imageResult, decisionResult
                const renderNodes = new Map()
                globalThis.host = {
                    registerRenderNode(node) {
                        if (!node || typeof node.id !== "string" || typeof node.render !== "function" || renderNodes.has(node.id))
                            throw Error("渲染节点无效或重复")
                        renderNodes.set(node.id, node.render)
                    },
                    hasPermission: name => hasPluginPermission(name),
                    readMemoryTable: options => {
                        if (typeof readSessionTable !== "function") throw new Error("未获准读取会话记忆。")
                        return JSON.parse(readSessionTable(JSON.stringify(options)))
                    },
                    readMessages: (options = {}) => {
                        if (typeof readSessionMessages !== "function") throw new Error("未获准读取消息正文。")
                        return JSON.parse(readSessionMessages(JSON.stringify(options)))
                    },
                    onMessageEdited(fn) { edited = fn },
                    onReplyCompleted(fn) { replyCompleted = fn },
                    onDecisionResult(fn) { decisionResult = fn },
                    onImageResult(fn) { imageResult = fn },
                    onSession(fn) { session = fn },
                    onActivate(fn) { activate = fn },
                    onRender(fn) { render = fn },
                    onTavernPages(fn) { pages = text => renderNodes.size ? fn(text, renderNodes) : fn(text) },
                    onCompose(fn) { compose = fn },
                    onResult(fn) { result = fn }
                }
                ;(() => {
                    $script
                })()
                $call
            """.trimIndent(), filename = entry)
        } ?: error("插件响应超时。")
    } catch (_: QuickJsInterruptedException) {
        PluginLog.write(source, "插件执行超时。", "ERROR")
        error("插件执行超时。")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PluginLog.write(source, e.message ?: "插件执行失败", "ERROR")
        throw e
    } finally {
        js.close()
    }
}

internal suspend fun PluginPackage.validateRenderNodes() {
    val registered = runScript("渲染节点", "JSON.stringify([...renderNodes.keys()])")
    require(Json.decodeFromString<Set<String>>(registered) == renderNodes.map { it.id }.toSet()) {
        "注册的渲染节点与插件清单不一致。"
    }
}

internal suspend fun PluginPackage.activate() {
    runScript("激活", """
        if (typeof activate === "function") await activate()
        else if (${views.isEmpty() && renderNodes.isEmpty()}) throw new Error("未注册应用启动回调。")
        "ok"
    """)
}

/** 只返回插件主动选择的待更新节点。脚本没有跨会话、跨插件的任意查询入口。 */
internal suspend fun PluginPackage.requestUpdates(
    chatId: Int, isAssistant: Boolean, reason: String, pending: List<MessageEdited>, context: PluginContext? = null
): Set<Int> {
    if (reason !in sessionEvents || !allows(EditEvents)) return emptySet()
    val output = runScript("会话 $chatId · $reason", """
        if (typeof session !== "function") throw new Error("未注册会话回调。")
        const requested = []
        await session({
            chatId: $chatId, isAssistant: $isAssistant, reason: "$reason",
            pendingEdits: () => JSON.parse(pendingJson()),
            requestUpdate: id => requested.push(id)
        })
        JSON.stringify(requested)
    """, context) {
        function("pendingJson") {
            buildJsonArray {
                for (event in pending) addJsonObject {
                    put("messageId", event.messageId)
                    put("contentRevision", event.contentRevision)
                    put("extensionInvalidated", event.extensionInvalidated)
                }
            }.toString()
        }
    }
    return Json.parseToJsonElement(output).jsonArray.map { it.jsonPrimitive.int }.toSet()
}

internal suspend fun PluginPackage.timelineTitle(
    event: MessageEdited, text: String?, isAssistant: Boolean, refresh: Boolean = false, preview: Boolean = false,
    context: PluginContext? = null
): String? {
    if (!preview && !allows(EditEvents)) return null
    val output = runScript("会话 ${event.chatId} · 消息 ${event.messageId}", """
        if (typeof edited !== "function") throw new Error("未注册消息编辑回调。")
        let extension
        const handled = await edited({
            chatId: ${event.chatId}, messageId: ${event.messageId}, isAssistant: $isAssistant,
            contentRevision: ${event.contentRevision}, extensionInvalidated: ${event.extensionInvalidated},
            reason: "${if (refresh) "refresh" else "edit"}",
            readText: async () => {
                if (typeof readCurrentText !== "function") throw new Error("未获准读取消息正文。")
                return readCurrentText()
            },
            saveExtension: async value => {
                if (!${preview || allows(WriteExtension)}) throw new Error("未获准写入插件自身数据。")
                extension = value
            }
        })
        handled === false ? "skip" : JSON.stringify(extension ?? null)
    """, context) {
        if (text != null && (preview || allows(ReadMessage))) function("readCurrentText") { text }
    }
    if (output == "skip" || (!preview && output == "null")) return null
    check(preview || allows(WriteExtension)) { "未获准写入插件自身数据。" }
    val title = (Json.parseToJsonElement(output) as? JsonObject)?.get("title") as? JsonPrimitive
    require(title != null && title.isString && title.content.isNotBlank()) { "时间线条目缺少有效标题。" }
    return title.content
}

/** 输入通过绑定传递，正文和角色名称不拼入可执行脚本。 */
internal suspend fun SelectedView.render(
    roles: Map<String, String>, text: String? = null, revision: Int = 0, extension: String? = null, source: String = slot.key,
    context: PluginContext? = null
): PluginLayout? {
    val home = slot == ViewSlot.Home
    if (!plugin.allows(if (home) ReadRoles else ReadMessage)) return null
    val input = buildJsonObject {
        put("slot", slot.key)
        if (home) putJsonArray("roles") {
            for ((id, name) in roles) addJsonObject { put("id", id); put("name", name) }
        } else {
            put("text", requireNotNull(text))
            put("revision", revision)
            put("role", roles.keys.single())
            if (extension != null) put("extension", extension)
        }
    }
    val result = plugin.runScript(source, """
        if (typeof render !== "function") throw new Error("未注册界面回调。")
        JSON.stringify(await render(JSON.parse(viewInput())) ?? null)
    """, context) {
        function("viewInput") { input.toString() }
    }
    if (result == "null") return null
    return parseLayout(result, slot, roles.keys)
}
