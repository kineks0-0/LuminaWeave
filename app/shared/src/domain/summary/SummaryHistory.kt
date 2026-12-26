package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*

/** 定位原文时区分阶段、引用它的概述和当前真正发给模型的版本。下标从 0 开始。 */
internal data class SummaryTrace(
    val message: ChatMessage, val hidden: Boolean, val stage: MemorySummary?, val used: MemorySummary?,
    val references: List<MemorySummary>, val first: MemorySummary?, val skipped: Boolean
)

internal data class RecompressionStep(val record: MemorySummary, val read: IntRange, val reference: IntRange?)

internal data class RecompressionPlan(
    val branch: Branch, val at: Int, val steps: List<RecompressionStep>, val retained: List<MemorySummary>
) {
    val rawRanges get() = steps.map { it.read }.filterNot { it.isEmpty() }
}

internal fun List<MemorySummary>.affectedBy(index: Int): List<Int> {
    val affected = mutableSetOf<Int>()
    for (row in this) {
        if (row.stale) continue
        if (index in row.range && row.kind != SummaryKind.Merge ||
            row.reference?.range?.contains(index) == true || row.dependencies.any { it in affected }) {
            affected.add(row.version)
        }
    }
    return affected.toList()
}

private val MemorySummary.slot get() = Triple(kind, start, covered)

internal class SummaryHistory(
    val branch: Branch, val context: MessageContext, records: List<MemorySummary> = branch.summaries
) {
    val at = context.path.size
    val versions = records.filter { it.at <= at }
    private val slots = versions.associateBy { it.slot }
    val current = slots.values.sortedBy { it.version }.filterNot { row ->
        row.stale && versions.any { newer ->
            newer.version > row.version && newer.kind == SummaryKind.Stage && newer.start <= row.start && newer.covered >= row.covered
        }
    }
    private val byVersion = versions.associateBy { it.version }

    // 来源的正文或依赖版本失效时保留本地记录，避免旧内容经由概述重新进入请求。
    val valid = buildList<MemorySummary> {
        val validVersions = mutableSetOf<Int>()
        for (row in current) {
            if (row.stale || row.dependencies.any { it !in validVersions }) continue
            val source = row.source ?: if (row.kind == SummaryKind.Cumulative) MemorySource(row.range) else null
            if (source != null && !context.allows(source)) continue
            if (row.reference != null && !context.allows(row.reference)) continue
            add(row)
            validVersions.add(row.version)
        }
    }
    val overview = valid.lastOrNull { it.kind == SummaryKind.Overview }
    val stages = valid.filter { it.kind == SummaryKind.Stage }.sortedBy { it.start }
    val selected = buildList<MemorySummary> {
        val merged = valid.filter { it.kind == SummaryKind.Merge || it.kind == SummaryKind.Cumulative }
            .maxByOrNull { it.covered }
        if (merged != null) add(merged)
        for (stage in stages) if (stage.start >= (lastOrNull()?.covered ?: 0)) add(stage)
    }
    val covered get() = selected.lastOrNull()?.covered ?: 0
    val pending = current.filter { it.kind != SummaryKind.Overview && it !in valid }

    fun prefix(): List<PromptPart> = buildList {
        var start = 0
        for (record in selected) {
            for (index in start until record.start) {
                val body = context.prompt(index)
                if (body.isNotBlank()) add(context.input.historyPart(context.path[index], body))
            }
            add(record.part)
            start = record.covered
        }
    }

    // 溯源沿生成时的版本回查。重压才会用 latest 替换为同一阶段的现行版本。
    fun inputs(record: MemorySummary) = record.dependencies.mapNotNull(byVersion::get)

    fun previous(record: MemorySummary) =
        versions.filter { it.slot == record.slot && it.version < record.version }.asReversed()

    fun originals(record: MemorySummary): IntRange? {
        val range = when (record.kind) {
            SummaryKind.Merge, SummaryKind.Overview -> return null
            SummaryKind.Stage -> record.source?.range ?: return null
            SummaryKind.Cumulative -> record.source?.range ?: run {
                val start = if (record.baseVersion == null) 0 else byVersion[record.baseVersion]?.covered ?: return null
                start until record.covered
            }
        }
        return range.takeIf { !it.isEmpty() && it.first >= 0 && it.last < at }
    }

    fun trace(index: Int): SummaryTrace {
        val message = context.path[index]
        val hidden = message.hiddenFromPrompt || context.prompt(index).isBlank()
        val stage = current.lastOrNull { it.kind == SummaryKind.Stage && index in it.range }
            ?: current.filter { it.kind == SummaryKind.Cumulative && index in it.range }.minByOrNull { it.covered }
        val first = versions.firstOrNull { record ->
            index in record.range && originals(record)?.contains(index) == true &&
                record.source?.filtered?.get(index)?.isBlank() != true
        }
        val skipped = stage?.source?.filtered?.get(index)?.isBlank() == true
        return SummaryTrace(message, hidden, stage, selected.firstOrNull { !hidden && index in it.range },
            current.filter { it.reference?.range?.contains(index) == true }, first, skipped)
    }

    fun plan(index: Int): RecompressionPlan? {
        val trace = trace(index)
        if (trace.hidden) return null
        val stage = trace.stage ?: return null
        return plan(setOf(stage.version))
    }

    fun latest(version: Int): MemorySummary? = byVersion[version]?.let { slots[it.slot] }

    fun plan(replace: Set<Int>): RecompressionPlan {
        val affected = replace.toMutableSet()
        val records = current.filterNot { it.kind == SummaryKind.Overview }
        // 手动修正可能比依赖它的概述更新。按引用关系排序，使用同一阶段的现行版本。
        fun MemorySummary.dependsOn() = dependencies.mapNotNull { latest(it)?.version }
        do {
            val changed = records.filter { it.version !in affected && it.dependsOn().any(affected::contains) }
            affected.addAll(changed.map { it.version })
        } while (changed.isNotEmpty())
        val steps = mutableListOf<RecompressionStep>()
        val remaining = records.filter { it.version in affected }.toMutableList()
        while (remaining.isNotEmpty()) {
            val record = remaining.first { row -> remaining.none { it.version in row.dependsOn() } }
            val read = when (record.kind) {
                SummaryKind.Merge -> IntRange.EMPTY
                SummaryKind.Cumulative -> (byVersion[record.baseVersion]?.covered ?: 0) until record.covered
                else -> record.range
            }
            steps.add(RecompressionStep(record, read, record.reference?.range))
            remaining.remove(record)
        }
        return RecompressionPlan(branch, at, steps, records.filter { it.version !in affected })
    }
}
