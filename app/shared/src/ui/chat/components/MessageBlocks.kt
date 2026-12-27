package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.sdk.LocalBlockDiagnostics
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import io.github.kineks0_0.luminaweave.ui.components.LocalMarkdownImages
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val LocalMessageBlocks = compositionLocalOf<MessageBlocks?> { null }
internal val LocalMessageSegment = compositionLocalOf { 0 }

// 同一列表每帧只恢复一张可见卡片，离屏预加载不占用恢复顺序。
internal class CardQueue(private val flinging: State<Boolean>) {
    private val frame = Mutex()

    suspend fun awaitTurn(visible: () -> Boolean) {
        fun ready() = visible() && !flinging.value
        do {
            snapshotFlow { ready() }.first { it }
            frame.withLock { if (ready()) withFrameNanos {} }
        } while (!ready())
    }
}

internal class MessageBlocks(
    private val chat: Conversation,
    private val branch: Branch,
    private val message: ChatMessage,
    val plugin: MarkdownBlockPlugin,
    private val streaming: Boolean,
    val cards: CardQueue
) {
    val branchId get() = branch.id

    @Composable
    fun Render(offset: Int, source: String, closed: Boolean) {
        val block = "${plugin.id}:${LocalMessageSegment.current}:$offset"
        val interactive = closed && !streaming && !message.interrupted
        val errors = if (streaming || message.contentRevision != 0) null
            else chat.requestLog()?.get(chat.id, message.id)?.renderErrors
        val report: ((String?) -> Unit)? = if (errors == null) null else { error ->
            if (error == null) errors.remove(block) else errors[block] = error
        }
        key(chat.id, branch.id, message.id, message.contentRevision, block) {
            CompositionLocalProvider(LocalBlockDiagnostics provides report) {
                plugin.Render(
                    source, streaming, LocalMarkdownImages.current, message.extension(blockPrefix(branch.id) + block),
                    save = { if (interactive) chat.saveBlock(branch, message, block, it) },
                    choose = { text, data -> if (interactive) chat.chooseBlock(branch, message, text, data?.toString()) },
                    fallback = { BlockSource(source) }
                )
            }
        }
    }
}

@Composable
private fun BlockSource(source: String) {
    if (source.isBlank()) {
        Text("卡片内容为空", style = NoteTextStyle)
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Column {
        TextButton({ expanded = !expanded }) {
            ChatHint { Text(if (expanded) "收起源码" else "卡片无法显示 · 查看源码", style = NoteTextStyle) }
        }
        if (expanded) Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(Radius.Xs), color = Quiet) {
            SelectionContainer {
                Text(source, Modifier.padding(Spacing.Md.size), style = TypeScale.Caption, fontFamily = FontFamily.Monospace, color = Ink)
            }
        }
    }
}
