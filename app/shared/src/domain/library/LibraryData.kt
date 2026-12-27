package io.github.kineks0_0.luminaweave.domain.library

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryDraft
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.worldbook.DefaultScanDepth
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.PendingHistoryStart
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.llm.defaultModelName
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings

// model_use 中正数为会话，0 为新会话默认值，负数为独立的模型任务。
internal const val SummaryModel = -1
internal const val OrganizationModel = -2
internal const val PredictionModel = -3
internal const val ImageModel = -4

internal enum class TaskModel(val slot: Int, val label: String, val judge: Boolean = false) {
    Fast(-5, "快速模型"), Decision(-6, "判别模型", true),
    Title(-7, "会话标题"), Art(-8, "绘画提示词"), Fallback(-9, "LLM 判断"),
    Book(-10, "世界书", true), Memory(-11, "长期记忆", true), Illustration(-12, "自动插图", true),
    OpenUI(-13, "OpenUI", true), Plugin(-14, "第三方插件", true),
    ChatAgent(-15, "聊天辅助"), CardAgent(-16, "对话制卡");

    companion object {
        fun from(slot: Int) = entries.find { it.slot == slot }
    }
}

internal enum class PredictionTiming(val label: String) {
    Reply("仅回复后"), Session("回复后、切换会话时"), Active("回复后、切换会话、聚焦或清空时")
}

internal data class LibraryDrafts(val name: String? = null, val entries: Map<Int, EntryDraft> = emptyMap()) {
    // 正式条目排在新建草稿之前。后面的草稿先完成时，将中间的草稿顺移一位。
    fun publish(index: Int, position: Int) = copy(entries = (entries - index).mapKeys { (i, _) ->
        if (i in position until index) i + 1 else i
    })

    fun withoutEntry(index: Int) = copy(entries = (entries - index).mapKeys { (i, _) -> if (i > index) i - 1 else i })
}

internal class LibraryData {
    val drafts = mutableStateMapOf<String, LibraryDrafts>()
    fun drafts(id: String) = drafts[id] ?: LibraryDrafts()
    val items = mutableStateListOf<LibraryItem>()
    val roles = mutableStateListOf<Role>()
    fun role(id: String) = roles.first { it.id == id }
    val worldBooks = mutableStateMapOf<String, WorldBook>()
    val pinned = mutableStateListOf<Role>()
    val books = mutableStateListOf<Pair<Role, String>>()
    val globalBooks = mutableStateListOf<String>()
    var globalScripts by mutableStateOf(emptyList<RegexScript>())
    var recursionSteps by mutableIntStateOf(0)
    var bookBudget by mutableIntStateOf(0)
    var allowAgentBooks by mutableStateOf(true)
    var scanDepth by mutableIntStateOf(DefaultScanDepth)
    val personaBooks = mutableStateMapOf<String, List<String>>()
    val chatBooks = mutableStateMapOf<Int, ChatBooks>()
    val personas = mutableStateMapOf<PersonaUse, String>()
    val profiles = mutableStateMapOf<String, Persona>()
    val presets = PromptPreset.builtIns.toMutableStateList()
    val presetIds = mutableStateMapOf<Int, String>()
    val settings = mutableStateMapOf<String, Lazy<PromptSettings>>()
    fun preset(chat: Int): PromptPreset {
        val id = presetIds[chat] ?: return PromptPreset.Standard
        return presets.toList().firstOrNull { it.id == id } ?: PromptPreset.Standard
    }
    fun settingsFor(preset: PromptPreset) = settings[preset.id]?.value ?: preset.defaults
    val models = mutableStateMapOf<Int, String>()
    val services = mutableStateMapOf<String, ChatService>()
    val configs = mutableStateMapOf<String, ChatModel>()
    fun hasModels(serviceId: String) = configs.values.any { it.serviceId == serviceId }
    var tokenUnit by mutableStateOf(TokenUnit.K)
    var requestTimeInMs by mutableStateOf(false)
    var retries by mutableIntStateOf(1)
    var predictReply by mutableStateOf(true)
    var sendCandidate by mutableStateOf(true)
    var predictionTiming by mutableStateOf(PredictionTiming.Session)
    var predictSuffix by mutableStateOf(false)
    var predictionDelay by mutableIntStateOf(800)
    val predictionModel get() = models[PredictionModel]
    val defaultPersona get() = personas[PersonaUse(0)]
    val defaultModel get() = models[0]
    val imageModel get() = configs[models[ImageModel]]?.takeIf { it.modalities.supportsImage() }
    fun textModel(id: String?) = configs[id]?.takeIf { it.modalities.chat }
    fun fastId(chat: Int, overrideId: String? = null) = overrideId ?: models[TaskModel.Fast.slot] ?: models[chat]
    fun fastModel(chat: Int, overrideId: String? = null) = textModel(fastId(chat, overrideId))

    fun separateJudge(use: TaskModel) = models[use.slot] != null || models[TaskModel.Decision.slot] != null ||
        models[TaskModel.Fallback.slot] != null || models[TaskModel.Fast.slot] != null

    fun supportsTask(slot: Int, id: String) = supportsTask(slot, configs[id]?.modalities)

    private fun supportsTask(slot: Int, types: Modalities?): Boolean {
        return when {
            slot == ImageModel -> types?.supportsImage() == true
            slot == TaskModel.Decision.slot -> types?.decisions == true
            TaskModel.from(slot)?.judge == true -> types?.decisions == true || types?.chat == true
            else -> types?.chat != false
        }
    }
    fun invalidModelUses() = models.filterNot { (slot, id) -> supportsTask(slot, id) }.keys
    fun affectedUses(model: ChatModel) = models.filter { (slot, id) ->
        id == model.id && !supportsTask(slot, model.modalities)
    }.keys
    val summaryModel get() = models[SummaryModel]
    val organizationModel get() = models[OrganizationModel]

    fun seed() {
        roles.add(Role.Assistant)
        items.add(Role.Assistant.item)
    }

    fun persona(chat: Conversation, path: List<ChatMessage> = chat.messages, origin: Branch = chat.active): String? {
        val branch = origin.id
        if (origin == chat.active) chat.pendingPersona?.let { use ->
            val matches = if (use.node == PendingHistoryStart) path.isEmpty() else path.lastOrNull()?.id == -use.node
            if (matches) personas[use]?.let { return it }
        }
        // 只从当前可见路径向前找，回看历史时不会套用后续切换的身份。
        for (message in path.asReversed()) {
            personas[PersonaUse(chat.id, branch, message.id)]?.let { return it }
        }
        return personas[PersonaUse(chat.id, branch)] ?: personas[PersonaUse(chat.id)]
    }

    fun item(id: String?) = items.toList().firstOrNull { it.id == id }
    fun name(id: String?) = item(id)?.let { displayName(it) }

    // 自动命名的模型沿用原始 ID 存储，改 ID 后名称随之更新。
    fun displayName(item: LibraryItem) =
        if (item.kind == Kind.Model && item.title == configs[item.id]?.modelId) defaultModelName(item.title) else item.title

    fun book(id: String) = worldBooks[id] ?: WorldBook(id, name(id).orEmpty())
    fun book(item: LibraryItem) = worldBooks[item.id] ?: WorldBook(item.id, item.title)
    fun owners(id: String): Set<String> = books.filter { it.second == id }.mapTo(mutableSetOf()) { it.first.id }

    fun modelLabel(id: String?): String? {
        val title = name(id) ?: return null
        val service = services[configs[id]?.serviceId] ?: return title
        return "$title · ${service.name}"
    }

    fun saveRole(role: Role, bookIds: List<String>? = null, bundled: WorldBook? = null) {
        val index = roles.indexOfFirst { it.id == role.id }
        if (index == -1) {
            roles.add(role)
            items.add(role.item)
        } else {
            roles[index] = role
            items[items.indexOfFirst { it.id == role.id }] = role.item
            val pin = pinned.indexOfFirst { it.id == role.id }
            if (pin >= 0) pinned[pin] = role
        }
        if (bundled != null) {
            worldBooks[bundled.id] = bundled
            items.add(LibraryItem(bundled.id, Kind.Book, bundled.title))
        }
        if (bookIds == null) {
            books.forEachIndexed { i, (owner, id) ->
                if (owner.id == role.id) books[i] = role to id
            }
        } else {
            books.removeAll { it.first.id == role.id }
            for (id in bookIds) books.add(role to id)
        }
    }

    fun suggestName(kind: Kind, title: String, except: String? = null): String {
        val used = items.filter { it.kind == kind && it.id != except }.map { it.title }.toSet()
        if (title !in used) return title
        var n = 2
        while ("$title（$n）" in used) n++
        return "$title（$n）"
    }

    fun impact(item: LibraryItem, chats: List<Conversation>): List<String> = when (item.kind) {
        Kind.Character -> chats.filter { it.role.id == item.id }.map { it.title }
        Kind.Persona -> personas.filterValues { it == item.id }.keys
            .distinctBy { it.chat to it.branch }.map { use ->
                if (use.chat == 0) "新会话默认身份" else {
                    val title = chats.first { it.id == use.chat }.title
                    if (use.branch == 0) title else "$title · 分支 ${use.branch}"
                }
            }
        Kind.Book -> buildList {
            if (item.id in globalBooks) add("全局启用")
            for ((role, book) in books) if (book == item.id) add(role.title)
            for ((id, links) in personaBooks) if (item.id in links) add("身份「${name(id)}」")
            for (chat in chats) {
                val use = chatBooks[chat.id] ?: continue
                if (item.id in use.linked || item.id in use.disabled) add("会话「${chat.title}」")
            }
        }
        Kind.Model -> models.filterValues { it == item.id }.keys.map { modelUseLabel(it, chats) }
    }

    fun modelUseLabel(id: Int, chats: List<Conversation>) = when (id) {
        0 -> "聊天模型"
        SummaryModel -> "记忆压缩模型"
        PredictionModel -> "输入预测模型"
        ImageModel -> "生图模型"
        OrganizationModel -> "记忆整理模型"
        else -> TaskModel.from(id)?.label ?: chats.first { it.id == id }.title
    }

    fun remove(item: LibraryItem, replacement: LibraryItem?, chats: List<Conversation>) {
        when (item.kind) {
            Kind.Character -> {
                if (replacement != null) {
                    val role = role(replacement.id)
                    for (chat in chats.filter { it.role.id == item.id }) {
                        chat.branches.forEach { it.opening = -1 }
                        chat.role = role
                    }
                }
                roles.removeAll { it.id == item.id }
                pinned.removeAll { it.id == item.id }
                books.removeAll { it.first.id == item.id }
            }
            Kind.Persona -> {
                profiles.remove(item.id)
                personaBooks.remove(item.id)
                if (replacement != null) personas.filterValues { it == item.id }.keys.forEach { personas[it] = replacement.id }
            }
            Kind.Book -> {
                books.removeAll { it.second == item.id }
                globalBooks.remove(item.id)
                for ((id, links) in personaBooks.toMap()) {
                    if (item.id in links) personaBooks[id] = links - item.id
                }
                for ((id, use) in chatBooks.toMap()) {
                    if (item.id in use.linked || item.id in use.disabled) {
                        chatBooks[id] = ChatBooks(use.linked - item.id, use.disabled - item.id)
                    }
                }
                worldBooks.remove(item.id)
            }
            Kind.Model -> {
                models.filterValues { it == item.id }.keys.forEach { models.remove(it) }
                configs.remove(item.id)
            }
        }
        drafts.remove(item.id)
        items.remove(item)
    }
}
