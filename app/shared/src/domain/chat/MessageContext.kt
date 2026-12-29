package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.visibleIndices
import io.github.kineks0_0.luminaweave.domain.prompt.PromptInput
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applies
import io.github.kineks0_0.luminaweave.domain.regex.applyScripts
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.sdk.MessageStage

internal val Conversation.restrictsPrompts get() = scripts.any {
    it.applies(Target.User, null, false) || it.applies(Target.Reply, null, false) || it.applies(Target.Book, null, false)
}

internal fun Conversation.storyAt(path: List<ChatMessage>, branch: Branch) = when {
    !variablesEnabled -> null
    branch == active && (path === transcriptPath || path == messages) -> story
    else -> TavernStory(path.filterNot { it.interrupted }, branch.id, branch.tavernFrames)
}

internal fun Conversation.messageContext(
    path: List<ChatMessage> = messages, branch: Branch = active, turn: String = ""
) = MessageContext(path, PromptInput(turn = turn, role = role, settings = library.settingsFor(preset),
    persona = library.persona(this, path, branch)?.let { library.profiles[it] },
    scripts = scripts, story = storyAt(path, branch), compactBlocks = compactBlocks,
    profiles = library.profiles.toMap()), branch.memoryVersion)

/** 深度按完整可见路径计算。切批和缩短历史时保留原下标，按需加载正文。 */
internal class MessageContext(val path: List<ChatMessage>, val input: PromptInput, val memoryVersion: Int = 0) {
    val visible = path.visibleIndices()
    private val bodies = mutableMapOf<Int, String>()

    fun prompt(index: Int): String = bodies.getOrPut(index) {
        val message = path[index]
        if (message.hiddenFromPrompt) return@getOrPut ""
        val depth = visible.lastIndex - visible.binarySearch(index) + if (input.turn.isBlank()) 0 else 1
        input.promptText(message, depth)
    }

    private val compacted = mutableMapOf<Int, String>()
    fun compact(index: Int): String = compacted.getOrPut(index) {
        compactText(path[index], prompt(index), input.compactBlocks)
    }

    fun text(index: Int, stage: MessageStage): String {
        val message = path[index]
        return when (stage) {
            MessageStage.Raw -> message.text
            MessageStage.Expanded -> input.story?.text(message) ?: message.text
            MessageStage.Display -> {
                val target = if (message.fromUser) Target.User else Target.Reply
                val user = message.senderId?.let { input.profiles[it]?.name } ?: input.persona?.name
                input.scripts.applyScripts(text(index, MessageStage.Expanded), target, path.lastIndex - index, display = true) {
                    expandNames(it, input.role?.title ?: "角色", user)
                }
            }
            MessageStage.Prompt -> prompt(index)
            MessageStage.Compact -> compact(index)
        }
    }

    val modelPath = object : AbstractList<ChatMessage>() {
        override val size get() = path.size
        override fun get(index: Int) = path[index].copy(text = compact(index))
    }
}
