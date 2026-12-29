package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.prompt.LocalPrompt
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import io.github.kineks0_0.luminaweave.sdk.NativePlugin
import io.github.kineks0_0.luminaweave.sdk.RenderCachePolicy
import io.github.kineks0_0.luminaweave.sdk.RenderNode
import io.github.kineks0_0.luminaweave.sdk.RenderPoint
import kotlinx.serialization.json.*

internal const val ReadRoles = "role.list"
internal const val TavernSend = "tavern.send"
internal const val FillDraft = "draft.fill"
internal const val EditEvents = "message.edited"
internal const val ReadMessage = "message.read"
internal const val GenerateSummaries = "summary.generate"
internal const val ReadMemory = "memory.read"
internal const val WriteExtension = "extension.write"
internal const val ComposePrompt = "prompt.compose"
internal const val RequestDecision = "model.decide"
internal const val RequestModel = "model.request"

internal val ArtPluginId = IllustrationPlugin.id
internal const val GenerateImage = "image.generate"
internal const val ReplyEvents = "reply.completed"

internal val PluginPermissions = mapOf(
    ReplyEvents to "订阅回复完成事件",
    GenerateImage to "调用生图服务（可能产生费用）",
    EditEvents to "订阅消息编辑事件",
    ReadMessage to "读取消息正文",
    GenerateSummaries to "按需生成消息摘要（可能产生费用）",
    ReadMemory to "读取会话记忆",
    WriteExtension to "写入插件自身数据",
    ReadRoles to "读取角色名称与封面",
    TavernSend to "点击酒馆按钮发送消息或请求生成",
    FillDraft to "点击选项填入草稿",
    ComposePrompt to "编排提示词",
    RequestDecision to "自动请求判别模型或 LLM（可能产生费用）",
    RequestModel to "单独请求聊天模型"
)

internal data class ChatFeatures(
    val scanAfterRegex: Boolean = false, val tavern: Boolean = false, val frontend: PluginPackage? = null, val mvu: Boolean = false,
    val separateMvu: Boolean = false, val markdown: MarkdownBlockPlugin? = null,
    val uiLevel: OpenUILevel = OpenUILevel.Off, val uiModel: String? = null, val agentOverride: Boolean? = null,
    val compactBlocks: Map<String, String> = emptyMap(), val renderers: List<PluginPackage> = emptyList()
)

internal class RenderNodeDeclaration(
    val id: String, val stage: RenderPoint, val priority: Int, val cache: RenderCachePolicy,
    val version: String, val incremental: Boolean, val native: RenderNode? = null
) {
    constructor(node: RenderNode) : this(
        node.id, node.stage, node.priority, node.cache, node.version, node.incremental, node
    )
}

internal data class PluginPackage(
    val manifest: String,
    val script: String,
    val enabled: Boolean = false,
    val defaultEnabled: Boolean = false,
    val native: NativePlugin? = null
) {
    private val info = Json.parseToJsonElement(manifest).jsonObject
    val id = info.field("id")
    val tavernPages = id == TavernCompatibility.id
    val tavernApi = if (tavernPages) info["hostApi"]?.jsonPrimitive?.int ?: 1 else 0
    val builtIn = tavernPages || id in nativePlugins
    val name = info.field("name")
    val version = info.field("version")
    val entry = if (native == null) info.field("entry") else ""
    val scripts = if (native == null) info.pluginScripts(entry) else emptyList()
    val declarations = info["declarations"]?.jsonArray.orEmpty().associate {
        it.jsonObject.field("name") to it.jsonObject.field("purpose")
    }
    val views = info["views"]?.jsonObject.orEmpty().map { (key, name) ->
        val slot = ViewSlot.entries.firstOrNull { it.key == key } ?: error("未知的插件界面位置。")
        require(name.jsonPrimitive.isString && name.jsonPrimitive.content.isNotBlank())
        slot to name.jsonPrimitive.content
    }.toMap()
    val renderNodes = native?.renderNodes?.map(::RenderNodeDeclaration) ?: info["renderNodes"]?.jsonArray.orEmpty().map {
        val node = it.jsonObject
        val key = node.field("id")
        val point = when (node.field("stage")) {
            "afterRegex" -> RenderPoint.AfterRegex
            "afterParse" -> RenderPoint.AfterParse
            else -> error("未知的消息渲染阶段")
        }
        val policy = when (node["cache"]?.jsonPrimitive?.content) {
            null, "memory" -> RenderCachePolicy.Memory
            "persistent" -> RenderCachePolicy.Persistent
            "none" -> RenderCachePolicy.None
            else -> error("未知的渲染缓存策略")
        }
        val update = node["update"]?.jsonPrimitive?.content ?: "once"
        require(update == "once" || update == "incremental") { "未知的渲染更新方式" }
        RenderNodeDeclaration(key, point, node["priority"]?.jsonPrimitive?.int ?: 0, policy,
            node["version"]?.jsonPrimitive?.content ?: version, update == "incremental")
    }
    val browserNode = if (tavernPages) renderNodes.singleOrNull { it.incremental } else null
    val watch = if (browserNode == null) emptyList() else info.getValue("renderNodes").jsonArray.single()
        .jsonObject["watch"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    val owner get() = "plugin:$id"
    val scope = info["scope"]?.jsonPrimitive?.content ?: "session"
    val supportsChats get() = scope != "application"
    val sessionEvents = info["sessionEvents"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
    val requests = info["requests"]?.jsonObject.orEmpty().mapValues { (_, value) ->
        value.jsonPrimitive.also { require(it.isString && it.content.isNotBlank()) }.content
    }

    // 只匹配以本插件 ID 命名的 Markdown 围栏。未声明时保留正文。
    val compactBlock = info["compact"]?.jsonObject?.let {
        when (it.field("mode")) {
            "keep" -> null
            "omit" -> ""
            "replace" -> it.field("text")
            else -> error("未知的正文精简方式。")
        }
    }
    private val prompt = info["prompt"]?.jsonObject
    val scanAfterRegex = prompt?.get("scanAfterRegex")?.jsonPrimitive?.boolean == true

    // 场景、回复格式只在选中对应的界面时生效。
    val localPrompt = prompt?.takeUnless { it.size == 1 && "scanAfterRegex" in it }?.let { prompt ->
        require(views.keys.any { it != ViewSlot.Home } && ComposePrompt in declarations)
        val scene = prompt["scene"]?.let { prompt.field("scene") }.orEmpty()
        val format = prompt["format"]?.let { prompt.field("format") }.orEmpty()
        val structured = prompt["extension"]?.jsonPrimitive?.boolean == true
        require(!structured || (format.isNotBlank() && WriteExtension in declarations))
        LocalPrompt(name, scene, format, owner.takeIf { structured })
    }

    fun allows(permission: String) = permission in PluginPermissions && permission in declarations

    init {
        if (renderNodes.isNotEmpty()) {
            require(supportsChats && allows(ReadMessage)) { "消息渲染节点需要会话范围及读取消息正文权限。" }
            require(renderNodes.distinctBy { it.id }.size == renderNodes.size &&
                renderNodes.all { it.id.matches(Regex("[a-zA-Z0-9_.-]+")) }) { "渲染节点标识无效或重复。" }
            require(renderNodes.all { !it.incremental || it.stage == RenderPoint.AfterParse }) { "仅解析后的节点支持增量更新。" }
        }
        require(GenerateSummaries !in declarations || (supportsChats && ReadMessage in declarations)) { "生成摘要需声明读取消息正文的能力。" }
        require(tavernPages || TavernSend !in declarations) { "发送酒馆消息仅限酒馆适配包。" }
        if (tavernPages) {
            require(renderNodes.isEmpty() || renderNodes.size == 1 && browserNode != null) { "网页适配包只支持一个增量节点。" }
            require(tavernApi <= TavernCompatibility.hostApi) { "请先升级应用再安装此酒馆适配包。" }
            require(info["tavernPages"] == JsonPrimitive(true) && name == TavernCompatibility.name &&
                scope == "session" && views.isEmpty() &&
                (declarations.keys == setOf(ReadMessage) || declarations.keys == setOf(ReadMessage, FillDraft, WriteExtension) ||
                    declarations.keys == setOf(ReadMessage, FillDraft, WriteExtension, TavernSend)) &&
                sessionEvents.isEmpty() && requests.isEmpty() && prompt == null) { "此标识仅用于酒馆网页适配包。" }
        }
        require(!scanAfterRegex || (supportsChats && ComposePrompt in declarations)) { "世界书扫描需声明编排提示词的能力。" }
        require(info["sdk"] == JsonPrimitive(1)) { "插件需要不同版本的 SDK，目前支持 SDK 1。" }
        require(scope in setOf("application", "session", "both")) { "不支持该插件作用范围。" }
        require(requests.isEmpty() || (supportsChats && ComposePrompt in declarations)) { "独立请求需声明编排提示词的能力。" }
        require(sessionEvents.all { it in setOf("activate", "open", "manual") }) { "不支持该会话事件。" }
        for (slot in views.keys) {
            if (slot == ViewSlot.Home) require(scope != "session" && ReadRoles in declarations) { "首页需声明读取角色列表的能力。" }
            else require(supportsChats && ReadMessage in declarations) { "会话界面需声明读取消息正文的能力。" }
        }
        require(native != null || script.isNotBlank()) { "入口脚本为空。" }
    }

    private fun JsonObject.field(key: String): String {
        val field = this[key] as? JsonPrimitive
        require(field != null && field.isString && field.content.isNotBlank()) { "插件清单缺少 $key。" }
        return field.content
    }
}

internal fun JsonObject.pluginScripts(entry: String): List<String> {
    val modules = this["modules"]?.jsonArray.orEmpty().map {
        val name = (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content.orEmpty()
        require(name.endsWith(".js") && '/' !in name && '\\' !in name && name != entry) { "插件模块文件名无效。" }
        name
    }
    require(modules.distinct().size == modules.size) { "插件模块列表存在重复项。" }
    return modules + entry
}
