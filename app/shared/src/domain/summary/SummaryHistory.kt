package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*

/** 定位原文时区分阶段、引用它的概述和当前真正发给模型的版本。下标从 0 开始。 */
internal data class SummaryTrace(
    val message: ChatMessage, val hidden: Boolean, val stage: MemorySummary?, val used: MemorySummary?,
    val references: List<MemorySummary>, val first: MemorySummary?, val skipped: Boolean
)

internal data class RecompressionStep(
    val record: MemorySummary, val read: IntRange, val reference: IntRange?, val inputs: List<MemorySummary>
)

internal data class RecompressionPlan(
    val branch: Branch, private val path: List<ChatMessage>, val steps: List<RecompressionStep>, val retained: List<MemorySummary>
) {
    val at get() = path.size
    val versions = steps.mapTo(mutableSetOf()) { it.record.version }
    val complete = steps.isNotEmpty() && steps.all {
        it.inputs.size == it.record.dependencies.size &&
            (if (it.record.kind == SummaryKind.Merge) it.inputs.size >= 2 else !it.read.isEmpty())
    }
    val rawRanges get() = steps.map { it.read }.filterNot { it.isEmpty() }
    val retainedRanges get() = buildList {
        var end = 0
        for (record in (retained + steps.map { it.record }).sortedBy { it.start }) {
            if (end < record.start) add(end until record.start)
            end = maxOf(end, record.covered)
        }
        if (end < at) add(end until at)
    }
}

internal sealed interface RecompressionStatus {
    data class Running(val step: RecompressionStep, val number: Int, val total: Int) : RecompressionStatus
    data class Done(val previous: List<MemorySummary>, val updated: List<MemorySummary>) : RecompressionStatus
    data object Cancelled : RecompressionStatus
    data class Failed(val reason: String) : RecompressionStatus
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
    private val byVersion = versions.associateBy { it.version }
    private val slots = versions.associateBy { it.slot }
    val current = slots.values.sortedBy { it.version }.filterNot { row ->
        // 继续压缩可能重划阶段。旧分段及其概述只留作溯源，未重新覆盖的部分仍用原文。
        row.stale && versions.any { newer ->
            if (newer.version <= row.version || newer.manual) return@any false
            val read = originals(newer) ?: return@any false
            read.first < row.covered && read.last >= row.start
        }
    }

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

    // 溯源沿生成时的版本回查。重压时才换成同一阶段的现行版本。
    fun inputs(record: MemorySummary) = record.dependencies.mapNotNull(byVersion::get)

    fun previous(record: MemorySummary) =
        versions.filter { it.slot == record.slot && it.version < record.version }.asReversed()

    fun originals(record: MemorySummary): IntRange? {
        val range = when (record.kind) {
            SummaryKind.Merge, SummaryKind.Overview -> return null
            SummaryKind.Stage -> record.source?.range ?: return null
            SummaryKind.Cumulative -> {
                // 旧存档可能记录整段累计范围，基底已概括的前文不再重读。
                val saved = record.source?.range ?: record.range
                val start = if (record.baseVersion == null) 0 else byVersion[record.baseVersion]?.covered ?: return null
                maxOf(start, saved.first)..saved.last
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
        if (trace.hidden || trace.skipped) return null
        val stage = trace.stage ?: return null
        if (originals(stage)?.contains(index) != true) return null
        val replace = mutableSetOf(stage.version)
        // 只有相邻原文本身改过，才需要重做借用这条原文的独立阶段。
        for (row in trace.references) {
            if (trace.message.contentRevision != (row.reference?.revisions?.get(index) ?: 0)) replace.add(row.version)
        }
        return plan(replace)
    }

    fun plan(record: MemorySummary) = slots[record.slot]?.takeIf { it in current }?.let { plan(setOf(it.version)) }

    fun plan(replace: Set<Int>): RecompressionPlan {
        val records = current.filterNot { it.kind == SummaryKind.Overview }
        val available = valid.mapTo(mutableSetOf()) { it.version }
        val sourcesByVersion = records.associate { row -> row.version to inputs(row).mapNotNull { slots[it.slot] } }
        val affected = replace.toMutableSet()
        // 向前补齐已停用的来源，向后只更新实际引用了替换版本的摘要。
        do {
            val before = affected.size
            for ((version, sources) in sourcesByVersion) {
                if (sources.any { it.version in affected }) affected.add(version)
                if (version in affected) for (source in sources) {
                    if (source.version !in available) affected.add(source.version)
                }
            }
        } while (affected.size != before)
        val steps = mutableListOf<RecompressionStep>()
        val remaining = records.filter { it.version in affected }.associateBy { it.version }.toMutableMap()
        while (remaining.isNotEmpty()) {
            val record = remaining.values.first { row -> sourcesByVersion.getValue(row.version).none { it.version in remaining } }
            steps.add(RecompressionStep(record, originals(record) ?: IntRange.EMPTY, record.reference?.range,
                sourcesByVersion.getValue(record.version)))
            remaining.remove(record.version)
        }
        return RecompressionPlan(branch, context.path.toList(), steps,
            records.filter { it.version in available && it.version !in affected })
    }

    fun planAll() = plan(current.filterNot { it.kind == SummaryKind.Overview }.mapTo(mutableSetOf()) { it.version })
}
