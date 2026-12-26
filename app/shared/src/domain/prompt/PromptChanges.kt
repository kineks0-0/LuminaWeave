package io.github.kineks0_0.luminaweave.domain.prompt

internal data class PromptChange(val before: Int?, val after: Int?) {
    val label get() = when {
        before == null -> "新增"
        after == null -> "移除"
        else -> "修改"
    }
}

/** 先对齐已发送的角色和正文，再在相邻锚点间配对唯一的同名来源。 */
internal fun RequestSnapshot.changesTo(current: List<PromptPart>): List<PromptChange> = buildList {
    // 上次输入转入历史后可能跨过深度插入的世界书，先按消息编号单独对齐。
    val turn = parts.indexOfFirst { it.purpose == PromptPurpose.Turn }
    val carried = if (turn < 0) -1 else current.indexOfFirst {
        it.dialogue && it.source == "消息 $node" && it.role == parts[turn].role
    }
    val before = parts.indices.filterNot { carried >= 0 && it == turn }
    val after = current.indices.filterNot { it == carried }
    fun name(part: PromptPart) = if (part.source == "角色与身份") "角色设定" else part.source
    val gaps = differences(before.size, after.size) { i, j ->
        val old = parts[before[i]]
        val new = current[after[j]]
        old.role == new.role && old.text == new.text && old.dialogue == new.dialogue &&
            (!old.dialogue || old.source == new.source)
    }
    for (gap in gaps) {
        val old = gap.old.groupBy { name(parts[before[it]]) }
        val new = gap.new.groupBy { name(current[after[it]]) }
        var next = gap.new.first
        for (index in gap.old) {
            val i = before[index]
            val part = parts[i]
            val source = name(part)
            val j = new[source]?.singleOrNull()
            if (source.isBlank() || old[source]?.size != 1 || j == null || j < next ||
                part.role != current[after[j]].role || part.dialogue != current[after[j]].dialogue) {
                add(PromptChange(i, null))
            } else {
                while (next < j) add(PromptChange(null, after[next++]))
                add(PromptChange(i, after[j]))
                next = j + 1
            }
        }
        for (j in next..gap.new.last) add(PromptChange(null, after[j]))
    }
    if (carried >= 0 && parts[turn].text != current[carried].text) {
        val next = indexOfFirst { (it.after ?: -1) > carried }
        add(if (next < 0) size else next, PromptChange(turn, carried))
    }
}

internal enum class TextChange { Same, Deleted, Inserted }
internal data class TextRun(val text: String, val change: TextChange)

internal fun changedText(old: String, new: String): List<TextRun> = buildList {
    val a = old.codePoints().toArray()
    val b = new.codePoints().toArray()
    fun append(chars: IntArray, range: IntRange, change: TextChange) {
        if (!range.isEmpty()) add(TextRun(String(chars, range.first, range.count()), change))
    }
    var start = 0
    for (gap in differences(a.size, b.size) { i, j -> a[i] == b[j] }) {
        append(a, start until gap.old.first, TextChange.Same)
        append(a, gap.old, TextChange.Deleted)
        append(b, gap.new, TextChange.Inserted)
        start = gap.old.last + 1
    }
    append(a, start until a.size, TextChange.Same)
}

private data class Gap(val old: IntRange, val new: IntRange)

// Myers 最短编辑路径。优先保留靠前的相同正文，超出回溯表上限才按公共后缀截断。
private fun differences(n: Int, m: Int, same: (Int, Int) -> Boolean): List<Gap> {
    var start = 0
    while (start < minOf(n, m) && same(start, start)) start++
    var x = n
    var y = m
    if (x == start && y == start) return emptyList()
    val limit = 1024
    fun middle(): List<Gap> {
        while (x > start && y > start && same(x - 1, y - 1)) { x--; y-- }
        return listOf(Gap(start until x, start until y))
    }
    if (x == start || y == start || kotlin.math.abs(x - y) > limit) return middle()
    val paths = mutableListOf(intArrayOf(start))
    // 第 d 层下标 i 表示 i 次删除、d-i 次新增，记录该对角线抵达的最远横坐标。
    fun deletion(prev: IntArray, i: Int) = i == prev.size || (i > 0 && prev[i - 1] >= prev[i])
    for (d in 1..limit) {
        val prev = paths.last()
        val row = IntArray(d + 1)
        for (i in 0..d) {
            var u = if (deletion(prev, i)) prev[i - 1] + 1 else prev[i]
            var v = u + d - 2 * i
            while (u < x && v < y && same(u, v)) { u++; v++ }
            row[i] = u
            if (u != x || v != y) continue
            val reversed = mutableListOf<Gap>()
            var index = i
            for (step in d downTo 1) {
                val previous = paths[step - 1]
                val remove = deletion(previous, index)
                if (remove) index--
                val old = previous[index]
                val new = old + step - 1 - 2 * index
                if (old + (if (remove) 1 else 0) < x) {
                    if (x < u || y < v) reversed.add(Gap(x until u, y until v))
                    u = old + if (remove) 1 else 0
                    v = new + if (remove) 0 else 1
                }
                x = old
                y = new
            }
            reversed.add(Gap(x until u, y until v))
            return reversed.asReversed()
        }
        paths.add(row)
    }
    return middle()
}
