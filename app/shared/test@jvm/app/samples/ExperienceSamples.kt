package io.github.kineks0_0.luminaweave.app.samples

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.Nan
import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.prompt.LocalPrompt
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

private const val Novel = "visual_novel"
private const val Timeline = "timeline"

internal data class NovelReply(val speaker: String, val expression: String, val line: String, val choices: List<String>)

/** 先由消息节点检查正文版本，再由体验识别自己的数据。识别失败时沿用内置正文。 */
internal fun ChatMessage.novelReply(): NovelReply? {
    val payload = extension(Novel) ?: return null
    val data = try {
        Json.parseToJsonElement(payload) as? JsonObject ?: return null
    } catch (_: SerializationException) {
        return null
    }
    fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val choices = data["choices"] as? JsonArray ?: return null
    return NovelReply(
        data["speaker"].text() ?: return null,
        data["expression"].text() ?: return null,
        data["line"].text() ?: return null,
        choices.map { it.text() ?: return null }
    )
}

/** 独立的内存会话。没有持久化存储或模型配置，发送时走内置模拟回复。 */
internal class ExperienceSamples {
    private val library = LibraryData().apply { seed() }
    val events = MessageEvents()
    var shelf by mutableStateOf(false)
    val chats: List<Conversation>
    var timeline by mutableStateOf(false)
        private set
    var novelEdits by mutableIntStateOf(0)
        private set
    var timelineEdits by mutableIntStateOf(0)
        private set
    var lastNovelEdit by mutableStateOf<MessageEdited?>(null)
        private set
    var lastTimelineEdit by mutableStateOf<MessageEdited?>(null)
        private set

    init {
        val reply = ChatMessage(1, 0, false, "阿岚微笑着说：「你终于来了。」", extensions = mapOf(
            Novel to MessageExtension(0, """{"speaker":"阿岚","expression":"微笑","line":"你终于来了。","choices":["走上前","转身离开"]}""")
        ))
        val paths = listOf(
            Branch(1, listOf(reply), opening = 0),
            Branch(2, listOf(reply, ChatMessage(2, 1, true, "那封信呢？"), ChatMessage(3, 2, false, "阿岚递来一封信。")), opening = 0)
        )
        val lan = Role.Lan.copy(openings = listOf(reply.text))
        val stars = Branch(1, listOf(ChatMessage(1, 0, false, Role.Nan.opening)), opening = 0)
        chats = listOf(
            Conversation(1, lan, "东岸来信", "", paths, 1, null, ChatCompletions, library, events),
            Conversation(2, Role.Nan, "星轨观测", "", listOf(stars), 1, null, ChatCompletions, library, events)
        )
        setNovel(chats.first(), true)
        enableTimeline(true)
    }

    fun chat(id: Int) = chats.find { it.id == id }

    fun setNovel(chat: Conversation, enabled: Boolean) {
        chat.localPrompt = if (enabled) LocalPrompt(
            "视觉小说", "以${chat.role.title}的视角展开当前场景。", "逐句呈现对白，保留可以独立阅读的正文。"
        ) else null
        if (chats.none { it.localPrompt != null }) {
            events.unsubscribe(Novel)
        } else {
            events.subscribe(Novel) { event ->
                if (chats.any { it.id == event.chatId && it.localPrompt != null }) {
                    novelEdits++
                    lastNovelEdit = event
                }
            }
        }
    }

    fun enableTimeline(enabled: Boolean) {
        timeline = enabled
        if (enabled) events.subscribe(Timeline) {
            timelineEdits++
            lastTimelineEdit = it
        } else events.unsubscribe(Timeline)
    }
}
