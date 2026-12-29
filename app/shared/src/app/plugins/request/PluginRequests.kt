package io.github.kineks0_0.luminaweave.app.plugins.request

import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.plugins.DeveloperPlugins
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.messageContext
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.scriptList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** 脚本只收到用户在插件面板填写的查询。主组合、服务配置和凭据由宿主持有。 */
internal suspend fun PluginPackage.composeRequest(id: String, query: String): PluginPlan {
    require(allows(ComposePrompt) && id in requests && query.isNotBlank())
    val raw = runScript("编排 $id", """
        if (typeof compose !== "function") throw new Error("未注册提示词编排回调。")
        JSON.stringify(await compose({ id: requestId(), query: requestQuery() }))
    """) {
        function("requestId") { id }
        function("requestQuery") { query }
    }
    val spec = Json.parseToJsonElement(raw).jsonObject
    val derived = when (spec.required("base")) {
        "empty" -> false
        "chat" -> {
            require(allows(ReadMessage)) { "派生请求需声明读取消息正文的能力。" }
            true
        }
        else -> error("不支持的组合来源。")
    }
    val recent = spec["recent"]?.jsonPrimitive?.int ?: Int.MAX_VALUE
    require(recent >= 0)
    val scripts = spec.scriptList()
    val components = spec.getValue("components").jsonArray.map { element ->
        val item = element.jsonObject
        when (item.required("type")) {
            "base" -> {
                require(derived) { "独立组合不能继承主聊天。" }
                null
            }
            "text" -> {
                val part = PromptPart("system", item.required("text"), "$name · ${item.required("title")}")
                PromptComponent { add(part) }
            }
            "worldBook" -> {
                val depth = item["depth"]?.jsonPrimitive?.int ?: DefaultScanDepth
                require(depth >= 0)
                val entries = item.getValue("entries").jsonArray.map {
                    val entry = it.jsonObject
                    val keys = entry.getValue("keys").jsonArray.map { word ->
                        word.jsonPrimitive.also { require(it.isString && it.content.isNotBlank()) }.content
                    }
                    val rules = EntryRules(regex = entry["use_regex"]?.jsonPrimitive?.booleanOrNull,
                        whole = entry["matchWholeWords"]?.jsonPrimitive?.booleanOrNull == true)
                    WorldEntry(entry.required("title"), entry.required("text"), keys, rules = rules)
                }
                worldBookComponent(listOf(WorldBook(owner, item.required("title"), entries)), depth, "$name · 世界书", scripts)
            }
            else -> error("不支持的提示词组件。")
        }
    }
    require(components.count { it == null } <= 1) { "主组合只能展开一次。" }
    val stage = spec["stage"]?.jsonPrimitive?.content ?: "prompt"
    require(stage == "prompt" || stage == "compact") { "模型请求只能使用提示词或精简正文。" }
    return PluginPlan(id, query, derived, recent, components, scripts, stage == "compact")
}

private fun JsonObject.required(key: String) = getValue(key).jsonPrimitive
    .also { require(it.isString && it.content.isNotBlank()) }.content

internal class PluginPlan(
    val id: String, val query: String, val derived: Boolean,
    private val recent: Int, private val components: List<PromptStep?>, private val scripts: List<RegexScript> = emptyList(),
    private val compact: Boolean = false
) {
    // 仅在 base 所在位置展开主组合，格式交给插件，本轮查询始终只追加一次。
    fun compose(main: PromptPlan? = null): PromptResult {
        val parent = if (derived) requireNotNull(main).evaluate(debug = true) else null
        val input = parent?.input?.let { it.copy(history = it.history.takeLast(recent), scripts = it.scripts + scripts, compactHistory = compact) }
            ?: PromptInput(turn = query, scripts = scripts)
        val order = buildList {
            for (step in components) {
                if (step != null) add(step)
                else addAll(requireNotNull(parent).components.filterNot {
                    it === ChatComponents.turn || it === ChatComponents.format || it === ChatComponents.recall
                })
            }
            add(ChatComponents.turn)
        }
        return (parent?.derive(input, order) ?: PromptPlan(input, order).evaluate(debug = true)).result()
    }
}

internal class PluginPreview(
    val plugin: PluginPackage, val chat: Conversation, val branch: Int, val plan: PluginPlan,
    val result: PromptResult, val tokens: TokenCount, val model: ChatModel?, val service: ChatService?,
    val original: String = plan.query
)

private fun DeveloperPlugins.checkAccess(plugin: PluginPackage, chat: Conversation) {
    check(installed.any { it === plugin } && active(plugin, chat) && plugin.allows(ComposePrompt)) {
        "插件状态已变化，请重新预览。"
    }
}

private suspend fun PluginPlan.evaluate(chat: Conversation, original: String): PromptResult {
    val main = if (derived) chat.promptPlan(input = original) else null
    val filtered = main?.input?.promptTurn ?: chat.messageContext(turn = original).input.promptTurn
    check(filtered == query) { "提示词已变化，请重新预览。" }
    return withContext(Dispatchers.Default) { compose(main) }
}

internal suspend fun DeveloperPlugins.previewRequest(
    plugin: PluginPackage, chat: Conversation, id: String, query: String
): PluginPreview {
    checkAccess(plugin, chat)
    val branch = chat.active.id
    val plan = try {
        val filtered = chat.messageContext(turn = query.trim()).input.promptTurn
        require(filtered.isNotBlank()) { "查询已被提示词规则移除。" }
        plugin.composeRequest(id, filtered)
    } catch (e: IllegalArgumentException) {
        PluginLog.write("${plugin.name} · 会话 ${chat.id}", e.message ?: "请求编排失败", "ERROR")
        throw e
    }
    val result = plan.evaluate(chat, query.trim())
    val model = chat.memory.chatModel
    val tokens = withContext(Dispatchers.Default) { countInput(model, result.parts) }
    checkAccess(plugin, chat)
    check(chat.active.id == branch) { "分支已切换，请重新预览。" }
    return PluginPreview(plugin, chat, branch, plan, result, tokens, model, model?.let { chat.library.services[it.serviceId] }, query.trim())
}

internal suspend fun DeveloperPlugins.executeRequest(preview: PluginPreview, client: ChatClient): String {
    val chat = preview.chat
    val plugin = preview.plugin
    val model = checkNotNull(preview.model) { "请先配置聊天模型。" }
    val service = checkNotNull(preview.service)
    check(!service.needsKey) { "请先填写 API 密钥。" }
    check(plugin.allows(RequestModel)) { "插件未声明单独请求模型的能力。" }
    check(preview.tokens.total <= model.inputLimit) { "超出输入预算，请缩短查询或历史。" }
    fun current() {
        checkAccess(plugin, chat)
        check(chat.active.id == preview.branch && model.matchesExceptThinking(chat.memory.chatModel) &&
            chat.library.services[model.serviceId] === service) { "分支或模型已变化，请重新预览。" }
    }
    current()
    val latest = preview.plan.evaluate(chat, preview.original)
    current()
    check(latest.parts == preview.result.parts) { "提示词已变化，请重新预览。" }
    val answer = StringBuilder()
    val effort = Effort.None.takeIf { service.preset == ServicePreset.DeepSeek && service.protocol == ServiceProtocol.ChatCompletions }
    client.forTask("插件 · ${plugin.name}").stream(service, model, latest.parts, retries = 0, onSent = {}, onText = { answer.append(it) }, effort = effort)
    current()
    // 插件只接收它自己的模型结果。回调失败时仍可查看已计费的原始回复。
    val output = answer.toString()
    val text = try {
        plugin.runScript("会话 ${chat.id} · 结果处理", """
            typeof result === "function"
                ? String(await result({ id: requestId(), text: responseText() }) ?? responseText())
                : responseText()
        """) {
            function("requestId") { preview.plan.id }
            function("responseText") { output }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        output
    }
    current()
    return text.ifBlank { output }
}
