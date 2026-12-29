package io.github.kineks0_0.luminaweave.app.plugins.memory

import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.sdk.Fact

internal data class MemoryRevision(
    val sequence: Int, val recordedAt: Int, val manual: Boolean, val source: MemorySource?,
    val before: Fact?, val after: Fact?, val replaced: Fact?, val restoredFrom: Int?,
    val origins: List<MemorySource>
) {
    val action get() = when {
        restoredFrom != null -> "恢复"
        after == null -> "遗忘"
        before == null -> "新增"
        replaced != null -> "移动并覆盖"
        before.directory != after.directory -> "移动"
        else -> "更新"
    }
}

internal data class MemoryTurn(val number: Int, val range: IntRange, val changes: List<MemoryRevision>)

internal class MemoryHistory(val position: MemoryPosition, val revisions: List<MemoryRevision>) {
    fun versions(path: String): List<MemoryRevision> {
        val key = path.memoryPath() ?: return emptyList()
        return revisions.filter { it.after?.uniquePath == key }.asReversed()
    }

    // 与会话概览一样，相邻的用户发言和角色回复归为一轮。批量提取记在批末。
    fun turns(): List<MemoryTurn> = buildList {
        val path = position.path
        var start = 0
        var next = 0
        var number = 0
        while (next < revisions.size) {
            val end = if (path[start].fromUser && path.getOrNull(start + 1)?.fromUser == false) start + 2 else start + 1
            val first = next
            while (next < revisions.size && revisions[next].recordedAt <= end) next++
            number++
            if (next > first) add(MemoryTurn(number, start until end, revisions.subList(first, next)))
            start = end
        }
    }.asReversed()
}
