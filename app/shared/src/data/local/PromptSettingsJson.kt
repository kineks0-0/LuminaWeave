package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.*
import kotlinx.serialization.json.*

private const val PreviousCompressionInstruction =
    "将已有摘要和后续对话合并为一份简洁的累计摘要，保留人物关系、约定、关键事件与未决事项。只输出摘要，不续写对话。"

/** 旧版编排数组直接包含正文。新格式每套预设只保存一份文本，两个模块按 ID 引用。 */
internal fun readPromptSettings(
    chat: String, limit: Int, books: Boolean, keep: Int, compression: String?
): PromptSettings {
    val layout = Json.parseToJsonElement(chat)
    val texts = (layout as? JsonObject)?.getValue("texts")?.jsonObject.orEmpty().mapValues { (id, value) ->
        val row = value.jsonObject
        PromptText(row.getValue("title").jsonPrimitive.content, row.getValue("text").jsonPrimitive.content, id)
    }
    val blocks = readOrder(if (layout is JsonArray) layout else layout.jsonObject.getValue("order").jsonArray, texts)
    val memory = compression?.let { readCompression(Json.parseToJsonElement(it).jsonObject, texts) } ?: CompressionPreset()
    val used = (blocks + memory.blocks).mapNotNull { it.entry?.id }.toSet()
    val fields = layout as? JsonObject
    return PromptSettings(blocks.withTurn(), limit, books, keep, memory, texts.values.filterNot { it.id in used },
        fields?.get("scripts")?.scripts(), fields?.get("tavernSource")?.jsonPrimitive?.content)
}

internal fun readCompression(data: JsonObject, texts: Map<String, PromptText>) = CompressionPreset(
    data.getValue("useSnapshot").jsonPrimitive.boolean,
    readOrder(data.getValue("blocks").jsonArray, texts, compressing = true)
)

private fun readOrder(order: JsonArray, texts: Map<String, PromptText>, compressing: Boolean = false) =
    order.map { value ->
        val row = value.jsonObject
        val type = BlockType.valueOf(row.getValue("type").jsonPrimitive.content)
        val enabled = row.getValue("enabled").jsonPrimitive.boolean
        val role = row["role"]?.let { PromptRole.valueOf(it.jsonPrimitive.content) }
        val text = row["text"]?.jsonPrimitive?.content.orEmpty()
        when (type) {
            BlockType.Text -> {
                val entry = row["id"]?.let { texts.getValue(it.jsonPrimitive.content) }
                    ?: PromptText(row["title"]?.jsonPrimitive?.content ?: type.label, text)
                PromptBlock(type, enabled, entry = entry, role = role, depth = row["depth"]?.jsonPrimitive?.int)
            }
            BlockType.Main -> PromptBlock(type, enabled,
                if (compressing && text == PreviousCompressionInstruction) DefaultCompressionInstruction else text)
            else -> PromptBlock(type, enabled)
        }
    }

private fun writeOrder(blocks: List<PromptBlock>) = buildJsonArray {
    for (block in blocks) addJsonObject {
        put("type", block.type.name)
        put("enabled", block.enabled)
        block.entry?.let { put("id", it.id) }
        block.role?.let { put("role", it.name) }
        block.depth?.let { put("depth", it) }
        if (block.type == BlockType.Main) put("text", block.text)
    }
}

internal fun PromptSettings.chatJson() = buildJsonObject {
    tavernSource?.let { put("tavernSource", it) }
    scriptOverrides?.let { put("scripts", it.scriptsJson()) }
    putJsonObject("texts") {
        for (entry in texts) putJsonObject(entry.id) {
            put("title", entry.title)
            put("text", entry.text)
        }
    }
    put("order", writeOrder(order(false)))
}.toString()

internal fun CompressionPreset.toJsonObject() = buildJsonObject {
    put("useSnapshot", useSnapshot)
    put("blocks", writeOrder(blocks))
}

internal fun CompressionPreset.json() = toJsonObject().toString()
