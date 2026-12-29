package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernRow
import io.github.kineks0_0.luminaweave.domain.summary.affectedBy
import kotlinx.serialization.json.JsonObject

// 同一消息 ID 的父节点固定。保留后文时从删除处接一段新路径，其他分支仍沿用原节点。
internal suspend fun copyAfterDeletion(
    suffix: List<ChatMessage>, branch: Int, firstId: Int
): Map<Int, ChatMessage> {
    var parent = suffix.first().parentId
    var next = firstId
    val keys = mutableMapOf<String, String>()
    val patch = JsonObject(emptyMap())
    return buildMap {
        for (i in 1 until suffix.size) {
            val old = suffix[i]
            old.page?.preload()
            val row = TavernRow(old, patch).message(next++, parent, old.senderId, branch, branch, keys, preserveCommands = true)
            put(old.id, row.copy(interrupted = old.interrupted, sentAt = old.sentAt))
            parent = row.id
        }
    }
}

internal class MessageDeletion(
    chat: Conversation, val prefix: Int, suffix: List<ChatMessage>, val copies: Map<Int, ChatMessage>
) {
    val branch = chat.active.id
    val oldTip = suffix.last().id
    val tip = copies.values.lastOrNull()?.id ?: suffix.first().parentId
    val nextId = chat.nextMessageId + copies.size
    val opening = if (prefix == 0) -1 else chat.active.opening
    val orphans = suffix.mapNotNullTo(mutableSetOf()) { row ->
        row.id.takeIf { chat.tree.node(it).references == 1 }
    }
    val clearRequest = chat.lastRequest?.let { it.scope?.branch == branch || it.node in orphans } == true
    private val deleted = suffix.first()
    val position = if (copies.isEmpty()) 0 else remap(chat.historyPosition)

    // 生效位置可能晚于实际概括的范围。只重写删除点之后生效的版本。
    val summaries = chat.active.summaries.let { records ->
        val affected = records.affectedBy(prefix).toSet()
        records.mapNotNull { row ->
            if (row.at <= prefix || row.version in affected) return@mapNotNull null
            if (copies.isEmpty() && (row.covered > prefix || (row.reference?.range?.last ?: -1) >= prefix)) return@mapNotNull null
            if (row.stale && prefix in row.range) return@mapNotNull null
            row.copy(at = if (copies.isEmpty()) prefix else row.at - 1,
                covered = if (row.covered > prefix) row.covered - 1 else row.covered,
                source = row.source?.afterDeletion(prefix), reference = row.reference?.afterDeletion(prefix))
        }
    }

    fun remap(node: Int): Int = when (node) {
        deleted.id -> deleted.parentId.takeIf { it != 0 } ?: HistoryStart
        else -> copies[node]?.id ?: node
    }

    // 正数记录已生效的身份，负数记录回看时为下一次发送暂选的身份。
    val personas = buildMap<PersonaUse, String?> {
        val changed = suffix.mapTo(mutableSetOf()) { it.id }
        for ((use, persona) in chat.library.personas) {
            if (use.chat != chat.id || use.branch != branch) continue
            val old = kotlin.math.abs(use.node)
            if (old !in changed) continue
            put(use, null)
            val copy = copies[old] ?: continue
            put(use.copy(node = if (use.node < 0) -copy.id else copy.id), persona)
        }
    }
}
