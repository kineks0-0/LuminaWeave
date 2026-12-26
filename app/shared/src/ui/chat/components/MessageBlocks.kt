package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import io.github.kineks0_0.luminaweave.ui.components.LocalMarkdownImages

internal val LocalMessageBlocks = compositionLocalOf<MessageBlocks?> { null }
internal val LocalMessageSegment = compositionLocalOf { 0 }

internal class MessageBlocks(
    private val chat: Conversation,
    private val branch: Branch,
    private val message: ChatMessage,
    val plugin: MarkdownBlockPlugin,
    val streaming: Boolean
) {
    @Composable
    fun Render(offset: Int, source: String, fallback: @Composable () -> Unit) {
        val block = "${plugin.id}:${LocalMessageSegment.current}:$offset"
        key(chat.id, branch.id, message.id, message.contentRevision, block) {
            plugin.Render(
                source, streaming, LocalMarkdownImages.current, message.extension(blockPrefix(branch.id) + block),
                save = { if (!streaming) chat.saveBlock(branch, message, block, it) },
                choose = { text, data -> if (!streaming) chat.chooseBlock(branch, message, text, data?.toString()) },
                fallback = fallback
            )
        }
    }
}
