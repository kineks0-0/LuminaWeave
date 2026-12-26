package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.llm.countInput

internal const val RelatedEvents = "相关往事"

/** 每次合成独立保留组件结果。派生仅共享标记为复用的片段，不修改原组合。 */
internal class PromptComposition(
    val input: PromptInput,
    val components: List<PromptStep>,
    private val debug: Boolean,
    parent: PromptComposition? = null
) {
    // 先按组件列表计算，再按请求需要排列输出。调换位置或移除片段都不再次调用组件。
    private val outputs: Map<PromptComponent, PromptResult> = components.map { it.component }.distinct().associateWith { component ->
        val previous = parent?.outputs?.get(component)
        val reuse = previous != null && component.derivation == Derivation.Reuse
        val output = if (reuse) previous else component.evaluate(input, debug)
        if (previous == null || !debug) output else output.copy(traces = output.traces.map { trace ->
            when {
                reuse && trace.reason == "合成" -> trace.copy(reason = "复用")
                !reuse && trace.position != null -> trace.copy(reason = "重算 · ${trace.reason}")
                else -> trace
            }
        })
    }

    fun derive(
        input: PromptInput = this.input,
        components: List<PromptStep> = this.components
    ) = PromptComposition(input, components, debug, this)

    /** 允许重排、移除或替换已有片段。只有新增的输出组件需要计算。 */
    fun result(order: List<PromptStep> = components): PromptResult {
        val parts = mutableListOf<PromptPart>()
        val traces = if (debug) mutableListOf<PromptTrace>() else null
        val added = mutableMapOf<PromptComponent, PromptResult>()
        var previous: PromptComponent? = null
        for (step in order) {
            val component = step.component
            val result = outputs[component] ?: added.getOrPut(component) { component.evaluate(input, debug) }
            val output = if (step is BookGroup) result.group(step.position) else result
            // 默认预设中相邻的角色和身份沿用一条系统消息，保留各自的来源和定位。
            val join = component === ChatComponents.identity && previous === ChatComponents.character &&
                output.parts.isNotEmpty()
            if (output.parts.isNotEmpty()) previous = component
            val offset = if (join) parts.lastIndex else parts.size
            if (join) {
                val character = parts.last()
                val identity = output.parts.single()
                parts[offset] = PromptPart(
                    "system", "${character.text}\n${identity.text}", "角色与身份",
                    origins = mapOf(0 to character.source, character.text.length + 1 to identity.source)
                )
            } else parts.addAll(output.parts)

            if (traces != null) for (trace in output.traces) {
                traces.add(trace.copy(position = trace.position?.plus(offset)))
            }
        }
        val result = assemble(parts, traces.orEmpty())
        val model = input.scan.model ?: return result
        if (input.local?.output?.excerpts.isNullOrEmpty()) return result
        val index = result.parts.indexOfFirst { it.purpose == PromptPurpose.Recall && it.source == RelatedEvents }
        if (index < 0 || countInput(model, result.parts).total < model.inputLimit) return result
        // 补入的往事不挤占原有历史，也不单独触发压缩。
        return result.copy(parts = result.parts.filterIndexed { i, _ -> i != index }, traces = result.traces.map { trace ->
            val position = trace.position
            when {
                position == null || position < index -> trace
                position == index -> trace.copy(position = null, reason = "输入预算不足")
                else -> trace.copy(position = position - 1)
            }
        })
    }
}

/** 按原索引分组，同名同文的条目也各有位置。未输出的调试记录只在默认组显示一次。 */
private fun PromptResult.group(position: BookPosition): PromptResult {
    if (positions.isEmpty()) return if (position == BookPosition.Default) this else PromptResult(emptyList(), emptyList())
    val selected = mutableListOf<PromptPart>()
    val indexes = mutableMapOf<Int, Int>()
    parts.forEachIndexed { i, part ->
        if ((positions[i] ?: BookPosition.Default) == position) {
            indexes[i] = selected.size
            selected.add(part)
        }
    }
    val details = traces.mapNotNull { trace ->
        if (trace.position == null) trace.takeIf { position == BookPosition.Default }
        else indexes[trace.position]?.let { trace.copy(position = it) }
    }
    return PromptResult(selected, details)
}

private val outletToken = Regex("""\{\{outlet::([^{}]+)\}\}""", RegexOption.IGNORE_CASE)

/** 深度只数实际发送的对话。深度 0 紧跟最新对话，末尾的预设指令仍在它之后。 */
private fun assemble(parts: List<PromptPart>, traces: List<PromptTrace>): PromptResult {
    if (parts.none { it.injection != null || (it.purpose == PromptPurpose.Fixed && it.text.contains("{{outlet::", true)) }) {
        return PromptResult(parts, traces)
    }
    val outlets = parts.indices.filter { parts[it].injection?.outlet != null }
        .groupBy { parts[it].injection!!.outlet!! }
    val dialogue = parts.indices.filter { parts[it].dialogue }
    val depths = parts.indices.filter { parts[it].injection?.depth != null }.groupBy {
        val depth = parts[it].injection!!.depth!!
        when {
            dialogue.isEmpty() -> parts.size
            depth == 0 -> dialogue.last() + 1
            else -> dialogue[(dialogue.size - depth).coerceAtLeast(0)]
        }
    }
    val indexes = mutableMapOf<Int, Int>()
    val ordered = mutableListOf<PromptPart>()
    fun place(i: Int) {
        val part = parts[i]
        val text = if (part.purpose != PromptPurpose.Fixed || part.origins.isNotEmpty()) part.text else {
            outletToken.replace(part.text) { token ->
                outlets[token.groupValues[1]].orEmpty().joinToString("\n") { key ->
                    indexes[key] = ordered.size
                    parts[key].text
                }
            }
        }
        if (text.isBlank()) return
        indexes[i] = ordered.size
        ordered.add(part.copy(text = text, injection = null))
    }
    for (i in 0..parts.size) {
        depths[i]?.forEach(::place)
        val injection = parts.getOrNull(i)?.injection
        if (i < parts.size && injection?.depth == null && injection?.outlet == null) place(i)
    }
    val details = traces.map { trace -> trace.copy(position = trace.position?.let { indexes[it] }) }
    return PromptResult(ordered, details, activations = indexes.keys.mapNotNull { parts[it].injection?.activation })
}
