package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.sdk.OutputField
import io.github.kineks0_0.luminaweave.sdk.OutputPlugin
import kotlinx.serialization.json.*

internal object CardCaptions : OutputPlugin {
    override val id = "luminaweave.openui"
    override val name = "OpenUI"
    val field = OutputField(
        "按正文顺序为每个 openui-lang 卡片写一句独立说明，保留事实、选项顺序和待确认状态。没有卡片时返回空数组。",
        buildJsonObject { putJsonArray("cards") { add("地点依次为河岸、山顶、游船，尚未选择。") } },
        structure = "cards 为字符串数组，每张卡片一项。"
    )

    override fun receive(field: OutputField, data: JsonObject): JsonObject? {
        val cards = data["cards"] as? JsonArray ?: return null
        if (cards.isEmpty() || cards.any { it !is JsonPrimitive || !it.isString || it.content.isBlank() }) return null
        return JsonObject(mapOf("cards" to cards))
    }
}
