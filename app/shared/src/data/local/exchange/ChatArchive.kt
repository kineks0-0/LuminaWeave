package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.regex.scripts
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal enum class ChatFormat(val label: String) {
    LuminaWeave("LuminaWeave JSON"), FurryBar("FurryBar TXT"), SillyTavern("SillyTavern JSONL")
}

internal class ChatArchive(
    val format: ChatFormat, val count: Int, val branches: List<Branch>, val active: Int = 1,
    val title: String = "", val roleName: String = "", val card: Role? = null,
    private val furryBar: List<FurryBarMessage> = emptyList(),
    val hiddenCount: Int = 0, val omitted: Set<String> = emptySet()
) {
    val senders = furryBar.map { it.sender }.distinct()
    val branchCount get() = if (furryBar.isEmpty()) branches.size else 1

    fun importBranches(user: String?): List<Branch> {
        if (furryBar.isEmpty()) return branches
        require(user in senders || (senders.size == 1 && user == ""))
        val messages = furryBar.mapIndexed { index, item ->
            ChatMessage(index + 1, index, item.sender == user, item.body, sentAt = item.sentAt)
        }
        return listOf(Branch(1, messages))
    }
}

internal fun Conversation.chatText(includeHidden: Boolean = false) = active.messages.asSequence()
    .filter { includeHidden || !it.hiddenFromPrompt }.joinToString("\n\n") {
        val time = it.sentAt?.let { value -> "$value\n" }.orEmpty()
        "$time[${if (it.fromUser) "用户" else role.title}]\n${it.text}"
    }

internal suspend fun Conversation.chatJson(includeCard: Boolean): String {
    val avatar = if (includeCard) role.avatar?.read() else null
    val messages = branches.flatMap { it.messages }.distinctBy { it.id }.sortedBy { it.id }
    return buildJsonObject {
        put("format", "LuminaWeave")
        put("version", 1)
        put("title", title)
        put("role", role.title)
        if (includeCard) putJsonObject("card") {
            put("bio", role.bio)
            put("personality", role.personality)
            put("scenario", role.scenario)
            put("examples", role.examples)
            put("openings", JsonArray(role.openings.map(::JsonPrimitive)))
            put("defaultOpening", role.defaultOpening)
            put("scripts", role.scripts.scriptsJson())
            role.originalJson?.let { put("original", it) }
            avatar?.let { put("avatar", Base64.encode(it)) }
        }
        putJsonArray("messages") {
            for (message in messages) addJsonObject {
                put("id", message.id)
                put("parent", message.parentId)
                put("user", message.fromUser)
                put("text", message.text)
                message.sentAt?.let { put("sentAt", it) }
                if (message.interrupted) put("interrupted", true)
                if (message.hiddenFromPrompt) put("is_hidden", true)
            }
        }
        put("branches", JsonArray(branches.map { JsonPrimitive(it.messages.lastOrNull()?.id ?: 0) }))
        put("active", branches.indexOf(active))
    }.toString()
}

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content

private fun JsonObject.readCard(name: String): Role {
    val openings = getValue("openings").jsonArray.map { it.jsonPrimitive.content }
    val selected = getValue("defaultOpening").jsonPrimitive.int
    require(selected in openings.indices)
    return Role(Uuid.random().toString(), name, string("bio"), openings, selected,
        string("personality"), string("scenario"), string("examples"),
        avatar = get("avatar")?.let { LibraryImage.Bytes(Base64.decode(it.jsonPrimitive.content)) },
        originalJson = get("original")?.jsonPrimitive?.content, scripts = get("scripts").scripts())
}

internal fun readChatArchive(format: ChatFormat, bytes: ByteArray, onError: (String) -> Unit = {}): ChatArchive? {
    val source = bytes.decodeToString().removePrefix("\uFEFF")
    if (format == ChatFormat.SillyTavern) return readTavernChat(source, onError)
    val text = source.trimStart()
    if (format == ChatFormat.FurryBar) {
        val messages = readFurryBar(text) ?: return null
        return ChatArchive(format, messages.size, emptyList(), furryBar = messages)
    }
    return runCatching {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root.string("format") == "LuminaWeave" && root.getValue("version").jsonPrimitive.int == 1)
        val name = root.string("role")
        val messages = mutableMapOf<Int, ChatMessage>()
        for (item in root.getValue("messages").jsonArray) {
            val row = item.jsonObject
            val id = row.getValue("id").jsonPrimitive.int
            val parent = row.getValue("parent").jsonPrimitive.int
            require(id > parent && id !in messages && (parent == 0 || parent in messages))
            messages[id] = ChatMessage(id, parent, row.getValue("user").jsonPrimitive.boolean,
                row.string("text"), row["interrupted"]?.jsonPrimitive?.boolean ?: false,
                extensions = if (row["is_hidden"] == JsonPrimitive(true)) hiddenExtension(0) else emptyMap(),
                sentAt = row["sentAt"]?.jsonPrimitive?.contentOrNull)
        }
        val paths = root.getValue("branches").jsonArray.mapIndexed { index, tip ->
            val path = mutableListOf<ChatMessage>()
            var node = tip.jsonPrimitive.int
            while (node != 0) {
                val message = messages.getValue(node)
                path.add(message)
                node = message.parentId
            }
            Branch(index + 1, path.asReversed())
        }
        val active = root.getValue("active").jsonPrimitive.int
        require(active in paths.indices)
        ChatArchive(format, messages.size, paths, active + 1, root.string("title"), name,
            root["card"]?.jsonObject?.readCard(name))
    }.getOrNull()
}
