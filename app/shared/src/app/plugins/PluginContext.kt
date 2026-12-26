package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.summary.recent
import io.github.kineks0_0.luminaweave.sdk.MessageStage
import kotlinx.serialization.json.*

/** JS 回调只能读取授予它的这条路径。会提交模型请求的回调只接收提示词或精简正文。 */
internal class PluginContext(
    val chat: Conversation, val branch: Branch = chat.active, val path: List<ChatMessage> = chat.messages.toList(),
    private val model: Boolean = false
) {
    private val input by lazy { chat.messageContext(path, branch) }

    fun table(options: JsonObject): JsonObject? {
        val host = chat.replyExtensions as? NativeHost ?: return null
        if (host.provider(chat) == null) return null
        val id = options.getValue("table").jsonPrimitive.content
        val at = options["at"]?.jsonPrimitive?.int ?: path.size
        require(at in 0..path.size)
        val log = host.log(chat)
        val where = options["where"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content }
        val table = log.position(chat, branch, at).table(id, where) ?: return null
        val allowed = if (model) log.available(input).toSet() else null
        return buildJsonObject {
            put("id", table.id)
            put("label", table.label)
            putJsonArray("columns") {
                for (column in table.columns) addJsonObject {
                    put("id", column.id)
                    put("label", column.label)
                    put("type", column.type)
                    put("unit", column.unit)
                }
            }
            putJsonArray("rows") {
                for ((fact, recordedAt, source) in table.rows) {
                    if (allowed != null && fact !in allowed) continue
                    addJsonObject {
                        put("id", fact.id)
                        put("path", fact.path)
                        put("recordedAt", recordedAt)
                        if (source != null) putJsonArray("source") { add(source.first); add(source.last) }
                        putJsonObject("fields") {
                            for ((key, value) in fact.fields) {
                                val column = table.columns.first { it.id == key }
                                if (column.type == "number") put(key, value.toDouble()) else put(key, value)
                            }
                        }
                    }
                }
            }
        }
    }

    fun read(options: JsonObject): JsonArray {
        val recent = options["recent"]?.jsonPrimitive?.int ?: path.size
        val stage = options["stage"]?.jsonPrimitive?.content?.let { name ->
            MessageStage.entries.first { it.name.equals(name, ignoreCase = true) }
        } ?: MessageStage.Compact
        require(!model || stage == MessageStage.Prompt || stage == MessageStage.Compact) { "模型请求只能读取提示词或精简正文" }
        return buildJsonArray {
            if (options["summaries"] == JsonPrimitive(true)) {
                for (row in input.recent(recent)) addJsonObject {
                    put("id", row.id)
                    put("revision", row.revision)
                    put("fromUser", row.fromUser)
                    put("text", row.text)
                    put("summarized", row.summarized)
                }
            } else {
                val visible = if (model) input.visible else path.indices.toList()
                for (index in visible.takeLast(recent)) addJsonObject {
                    val message = path[index]
                    put("id", message.id)
                    put("revision", message.contentRevision)
                    put("fromUser", message.fromUser)
                    put("text", input.text(index, stage))
                }
            }
        }
    }
}

internal suspend fun DeveloperPlugins.generateSummaries(plugin: PluginPackage, context: PluginContext, recent: Int) =
    context.chat.memory.messages.generate(context.branch, context.path, recent) {
        plugin.allows(GenerateSummaries) && installed.any { it === plugin } && active(plugin, context.chat)
    }
