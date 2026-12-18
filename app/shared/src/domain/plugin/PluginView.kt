package io.github.kineks0_0.luminaweave.domain.plugin

import kotlinx.serialization.json.*

internal enum class ViewSlot(val key: String) {
    Home("home"), Reply("reply"), Chat("chat")
}

internal data class ViewChoice(val pluginId: String, val slot: ViewSlot)
internal data class SelectedView(val plugin: PluginPackage, val slot: ViewSlot) {
    val label get() = plugin.views.getValue(slot)
}

internal sealed interface ViewAction {
    data class OpenRole(val id: String) : ViewAction
    data class FillDraft(val text: String) : ViewAction
}

internal data class ViewNode(
    val type: String,
    val text: String = "",
    val role: String? = null,
    val action: Int? = null,
    val children: List<ViewNode> = emptyList()
)

/** Web 只引用本次返回的动作序号，两种渲染方式使用同一份动作和回退布局。 */
internal data class PluginLayout(val body: ViewNode, val actions: List<ViewAction>, val html: String?)

internal fun parseLayout(json: String, slot: ViewSlot, roles: Set<String>): PluginLayout {
    val result = Json.parseToJsonElement(json).jsonObject
    val actions = result["actions"]?.jsonArray.orEmpty().map { item ->
        val action = item.jsonObject
        when (action.getValue("type").jsonPrimitive.content) {
            "openRole" -> {
                val id = action.getValue("role").jsonPrimitive.content
                require(slot == ViewSlot.Home && id in roles)
                ViewAction.OpenRole(id)
            }
            "fillDraft" -> {
                val text = action.getValue("text").jsonPrimitive.content
                require(slot != ViewSlot.Home && text.isNotBlank())
                ViewAction.FillDraft(text)
            }
            else -> error("不支持该界面动作。")
        }
    }
    fun node(element: JsonElement, depth: Int): ViewNode {
        require(depth <= 12) { "插件布局层级过深。" }
        val data = element.jsonObject
        val type = data.getValue("type").jsonPrimitive.content
        val text = data["text"]?.jsonPrimitive?.content.orEmpty()
        val role = data["role"]?.jsonPrimitive?.content
        val action = data["action"]?.jsonPrimitive?.int
        if (action != null) require(action in actions.indices)
        val children = data["children"]?.jsonArray.orEmpty().map { node(it, depth + 1) }
        when (type) {
            "grid", "row", "column", "stack" -> require(children.isNotEmpty())
            "portrait" -> require(role in roles)
            "title", "text" -> require(text.isNotBlank())
            "button" -> require(text.isNotBlank() && action != null)
            else -> error("不支持该界面组件。")
        }
        return ViewNode(type, text, role, action, children)
    }
    val html = result["html"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    require(html == null || slot != ViewSlot.Reply) { "单条回复使用原生组件。" }
    return PluginLayout(node(result.getValue("body"), 0), actions, html)
}

internal fun parseViewAction(url: String): Int? {
    val prefix = "lumina://action/"
    if (!url.startsWith(prefix)) return null
    return url.removePrefix(prefix).toIntOrNull()?.takeIf { it >= 0 && url == prefix + it }
}
