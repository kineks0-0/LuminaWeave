package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose

internal enum class SummaryKind { Cumulative, Stage, Merge, Overview }

/** at 和 covered 都是分支内的消息条数。生效位置与概括到的最后一条消息可以不同。 */
internal data class MemorySummary(
    val version: Int,
    val at: Int,
    val covered: Int,
    val baseVersion: Int?,
    val text: String,
    val stale: Boolean = false,
    val source: MemorySource? = null,
    val kind: SummaryKind = SummaryKind.Cumulative,
    val reference: MemorySource? = null,
    val dependencies: List<Int> = listOfNotNull(baseVersion),
    val manual: Boolean = false
) {
    val details get() = buildJsonObject {
        put("kind", kind.name)
        source?.let { put("source", it.json()) }
        reference?.let { put("reference", it.json()) }
        if (dependencies.isNotEmpty()) put("dependencies", JsonArray(dependencies.map(::JsonPrimitive)))
        if (manual) put("manual", true)
    }.toString()

    fun withDetails(details: String?): MemorySummary {
        if (details == null) return this
        val values = Json.parseToJsonElement(details).jsonObject
        return copy(
            source = MemorySource.read(values), reference = MemorySource.read(values, "reference"),
            kind = values["kind"]?.jsonPrimitive?.content?.let { SummaryKind.valueOf(it) } ?: SummaryKind.Cumulative,
            dependencies = values["dependencies"]?.jsonArray?.map { it.jsonPrimitive.int } ?: dependencies,
            manual = values["manual"] == JsonPrimitive(true)
        )
    }

    val start get() = if (kind == SummaryKind.Stage) source?.range?.first ?: 0 else 0
    val range get() = start until covered
    val label get() = when (kind) {
        SummaryKind.Overview -> "会话概述 · 截至第 $covered 条"
        SummaryKind.Merge -> "阶段概述 · 第 1–$covered 条"
        SummaryKind.Cumulative -> "记忆摘要 · 第 1–$covered 条"
        SummaryKind.Stage -> "阶段摘要 · 第 ${start + 1}–$covered 条"
    }
    val part get() = PromptPart("system", "此前对话摘要\n$text", label, purpose = PromptPurpose.Summary)
}
