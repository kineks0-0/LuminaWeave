package io.github.kineks0_0.luminaweave.domain.summary

import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose

/** at 和 covered 都是分支内的消息条数。生效位置与概括到的最后一条消息可以不同。 */
internal data class MemorySummary(
    val version: Int,
    val at: Int,
    val covered: Int,
    val baseVersion: Int?,
    val text: String,
    val stale: Boolean = false,
    val source: MemorySource? = null
) {
    val details get() = source?.let { buildJsonObject { put("source", it.json()) }.toString() }
    val label get() = "记忆摘要 · 第 1–$covered 条"
    val part get() = PromptPart("system", "此前对话摘要\n$text", label, purpose = PromptPurpose.Summary)
}
