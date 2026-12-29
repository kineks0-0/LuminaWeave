package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** 一个插件只有一个订阅。按会话分别取消任务，切换分支不改变消息归属。 */
internal class TimelinePlugin(val plugin: PluginPackage) {
    private class Task(val chatId: Int, val session: Any, val edit: MessageEdited?, val reason: String)
    private val queue = Channel<Task>(Channel.UNLIMITED)
    private val sessions = mutableMapOf<Int, Any>()
    private val errors = mutableStateMapOf<Int, String>()
    private var running: Job? = null
    var activeChat by mutableStateOf<Int?>(null)
        private set
    var edits by mutableIntStateOf(0)
        private set

    fun error(chat: Conversation) = errors[chat.id]

    fun forget(chatId: Int) {
        sessions.remove(chatId)
        errors.remove(chatId)
        if (activeChat == chatId) running?.cancel()
    }

    fun session(chatId: Int, reason: String) {
        if (reason in plugin.sessionEvents && plugin.allows(EditEvents)) enqueue(chatId, null, reason)
    }

    private fun enqueue(chatId: Int, edit: MessageEdited?, reason: String) {
        queue.trySend(Task(chatId, sessions.getOrPut(chatId) { Any() }, edit, reason))
    }

    suspend fun listen(events: MessageEvents, lookup: (Int) -> Conversation?) = coroutineScope {
        if (!plugin.enabled || !plugin.supportsChats || !plugin.allows(EditEvents)) return@coroutineScope
        val unsubscribe = events.subscribe(plugin.owner) {
            if (lookup(it.chatId) != null) enqueue(it.chatId, it, "edit")
        }
        try {
            for (task in queue) {
                if (sessions[task.chatId] !== task.session) continue
                val chat = lookup(task.chatId) ?: continue
                activeChat = chat.id
                running = launch {
                    try {
                        if (task.edit != null) {
                            edits++
                            update(chat, task.edit, false)
                        } else {
                            refresh(chat, task.reason)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        PluginLog.write("${plugin.name} · 会话 ${chat.id}", e.message ?: "时间线更新失败", "ERROR")
                        errors[chat.id] = e.message?.lineSequence()?.firstOrNull()?.removePrefix("Error: ") ?: "插件执行失败。"
                    }
                }
                running?.join()
                running = null
                activeChat = null
            }
        } finally {
            unsubscribe()
            queue.cancel()
        }
    }

    private suspend fun refresh(chat: Conversation, reason: String) {
        val pending = chat.tree.messages.filter {
            it.contentRevision > 0 && it.extension(plugin.owner) == null
        }.map {
            MessageEdited(chat.id, it.id, it.contentRevision, plugin.owner in it.extensions)
        }.toList()
        val requested = plugin.requestUpdates(chat.id, chat.role.id == Role.Assistant.id, reason, pending, PluginContext(chat))
        // 脚本只能选择宿主本次列出的节点，不重发正文编辑事件。
        for (event in pending) if (event.messageId in requested) update(chat, event, true)
    }

    private suspend fun update(chat: Conversation, event: MessageEdited, refresh: Boolean) {
        val node = chat.tree.nodeOrNull(event.messageId) ?: return
        val message = node.message
        if (message.contentRevision != event.contentRevision || message.extension(plugin.owner) != null) return
        errors.remove(chat.id)
        val text = if (plugin.allows(ReadMessage)) message.text else null
        val branch = node.target
        val at = branch.messages.indexOfFirst { it.id == message.id } + 1
        val context = PluginContext(chat, branch, branch.messages.take(at))
        val title = plugin.timelineTitle(event, text, chat.role.id == Role.Assistant.id, refresh, context = context) ?: return
        currentCoroutineContext().ensureActive()
        if (plugin.allows(WriteExtension)) {
            val saved = chat.saveExtension(message.id, plugin.owner, MessageExtension(event.contentRevision, title))
            if (!saved && chat.tree.nodeOrNull(message.id)?.message?.contentRevision == event.contentRevision) {
                errors[chat.id] = "无法保存时间线条目。"
            }
        }
    }
}
