package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.DefaultScanDepth
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook

/** 用途决定预算和压缩边界。自定义提示词即使以 user 或 assistant 发送，也不属于会话原文。 */
internal enum class PromptPurpose { Fixed, Example, WorldBook, Summary, History, Turn, Recall, Format }

/** 一条消息可包含多个来源，origins 用正文起始偏移标记各段。请求只发送 role 和 text。 */
internal data class PromptPart(
    val role: String,
    val text: String,
    val source: String = "",
    val speaker: String = "",
    val origins: Map<Int, String> = emptyMap(),
    val purpose: PromptPurpose = PromptPurpose.Fixed,
    val injection: BookInjection? = null
) {
    val dialogue get() = purpose == PromptPurpose.History || purpose == PromptPurpose.Turn
    val roleLabel get() = PromptRole.entries.firstOrNull { it.wire == role }?.label ?: role
    val label get() = if (speaker.isBlank() || speaker == roleLabel) roleLabel else "$roleLabel · $speaker"
}

/** 按最终消息顺序划分历史，深度插入的世界书留在标签外。 */
internal fun List<PromptPart>.modelMessages(): List<PromptPart> {
    if (none { it.purpose == PromptPurpose.History }) return this
    return buildList {
        var inHistory = false
        for (part in this@modelMessages) {
            val history = part.purpose == PromptPurpose.History
            if (history != inHistory) add(if (history) historyStart else historyEnd)
            add(part)
            inHistory = history
        }
        if (inHistory) add(historyEnd)
    }
}

private val historyStart = PromptPart("system", "<对话历史>", "聊天历史")
private val historyEnd = PromptPart("system", "</对话历史>", "聊天历史")

/** 脚本收到的是带历史标签的完整请求。只有标签能原样还原时，才交回宿主自动分段。 */
internal fun List<PromptPart>.fromModelMessages(): List<PromptPart> {
    val parts = filterNot { it === historyStart || it === historyEnd }
    if (parts.modelMessages() == this) return parts
    return map { if (it.purpose == PromptPurpose.History) it.copy(purpose = PromptPurpose.Fixed) else it }
}

internal data class PromptPrefix(
    val messages: List<PromptPart>, val previousSource: String?, val currentSource: String?, val position: Int
)

/** 按模型收到的角色和正文比较，来源只用于定位。历史边界定位到相邻的历史消息。 */
internal fun List<PromptPart>.commonPrefix(previous: List<PromptPart>): PromptPrefix {
    val old = previous.modelMessages()
    val current = modelMessages()
    var i = 0
    while (i < old.size && i < current.size && old[i].role == current[i].role && old[i].text == current[i].text) i++
    val before = old.getOrNull(i)
    val after = current.getOrNull(i)
    val shared = if (before != null && after != null && before.role == after.role)
        after.text.commonPrefixWith(before.text) else ""
    val matched = current.subList(0, i)
    val prefix = if (after != null && shared.isNotEmpty()) matched + after.copy(text = shared) else matched
    // 整段新增或移除时，首个差异是合并片段之间的换行，来源从下一字符开始。
    fun PromptPart.appendedSource(other: PromptPart?) =
        if (other?.text == shared && text.getOrNull(shared.length) == '\n') origins[shared.length + 1] else null
    after?.appendedSource(before)?.let { source ->
        return PromptPrefix(prefix, null, source, indexOfFirst { it === after })
    }
    before?.appendedSource(after)?.let { return PromptPrefix(prefix, it, null, -1) }

    fun PromptPart.sourceAtChange() = origins.keys.filter { it <= shared.length }.maxOrNull()?.let { origins[it] }
        ?: source.ifBlank { roleLabel }
    val anchor = when {
        after === historyStart -> current[i + 1]
        after === historyEnd -> current[i - 1]
        else -> after
    }
    return PromptPrefix(prefix, before?.sourceAtChange(), after?.sourceAtChange(), indexOfFirst { it === anchor })
}

internal data class RequestScope(val branch: Int, val preset: String, val endpoint: String, val modelKey: String) {
    // 沿用快照的 model 列。旧记录只有模型名，不能确定服务归属，不再复用。
    constructor(branch: Int, preset: String, endpoint: String, model: ChatModel) : this(
        branch, preset, endpoint, buildJsonArray { add(model.serviceId); add(model.modelId) }.toString()
    )
}
internal data class RequestSnapshot(
    val node: Int, val sentAt: Long, val parts: List<PromptPart>, val scope: RequestScope? = null
)

/** 定位到同一条系统消息内的不同片段，不拆分发给服务端的消息。 */
internal data class PromptFragment(val position: Int, val source: String, val text: String)

internal fun List<PromptPart>.fragments(): List<PromptFragment> = buildList {
    this@fragments.forEachIndexed { index, part ->
        if (part.origins.isEmpty()) {
            add(PromptFragment(index, part.source, part.text))
        } else {
            val offsets = part.origins.keys.sorted()
            offsets.forEachIndexed { i, start ->
                val end = offsets.getOrNull(i + 1) ?: part.text.length
                add(PromptFragment(index, part.origins.getValue(start), part.text.substring(start, end)))
            }
        }
    }
}

/** 会话体验仅对本轮提供场景和回复要求，不修改角色卡或共享预设。 */
internal data class LocalPrompt(
    val name: String, val scene: String = "", val format: String = "", val extensionOwner: String? = null,
    val output: io.github.kineks0_0.luminaweave.domain.plugin.ReplyOutput? = null
)

internal data class PromptTrace(val source: String, val reason: String, val input: String, val position: Int?)
internal data class PromptResult(
    val parts: List<PromptPart>,
    val traces: List<PromptTrace>,
    val positions: Map<Int, BookPosition> = emptyMap(),
    val activations: List<String> = emptyList()
)

/** 从空组合开始时，只使用调用方传入的组件和数据。 */
internal class PromptPlan(
    val input: PromptInput = PromptInput(),
    val components: List<PromptStep> = emptyList()
) {
    constructor(
        role: Role,
        persona: Persona?,
        path: List<ChatMessage>,
        input: String,
        books: List<WorldBook>,
        settings: PromptSettings = PromptPreset.Standard.defaults,
        local: LocalPrompt? = null,
        profiles: Map<String, Persona> = emptyMap(),
        components: List<PromptStep> = settings.components,
        bookSources: Map<String, String> = emptyMap(),
        scanDepth: Int = DefaultScanDepth,
        summary: List<PromptPart>? = null,
        scripts: List<RegexScript> = settings.scripts + role.scripts,
        scan: ScanOptions = ScanOptions(path = path),
        story: TavernStory? = null, turnData: String? = null, compactBlocks: Map<String, String> = emptyMap()
    ) : this(chatInput(role, persona, path, input, books, settings, local, profiles, bookSources, scanDepth, summary, scripts, scan, story, turnData, compactBlocks), components)

    fun evaluate(debug: Boolean = false) = PromptComposition(input, components, debug)

    /** 缩短输入会重算历史和世界书，移除输出只影响最终消息。 */
    fun compose(
        debug: Boolean = false,
        recent: Int = input.history.size,
        omitHistory: Boolean = false,
        format: String? = null
    ): PromptResult {
        val main = evaluate(debug)
        if (recent >= input.history.size && !omitHistory && format == null) return main.result()
        val selected = if (recent < input.history.size) {
            main.derive(input.copy(history = input.history.takeLast(recent)))
        } else main
        val order = components.map { component ->
            when {
                component === ChatComponents.history && omitHistory -> PromptComponent {
                    skip("聊天历史", "匹配后移除 ${it.history.size} 条消息")
                }
                component === ChatComponents.format && format != null -> PromptComponent {
                    if (format.isNotBlank()) {
                        add(PromptPart("system", format, "派生 · 回复格式"), "替换回复格式", it.local?.format.orEmpty())
                    }
                }
                else -> component
            }
        }
        return selected.result(order)
    }
}

private fun chatInput(
    role: Role, persona: Persona?, path: List<ChatMessage>, input: String,
    books: List<WorldBook>, settings: PromptSettings, local: LocalPrompt?, profiles: Map<String, Persona>,
    bookSources: Map<String, String>, scanDepth: Int, summary: List<PromptPart>?, scripts: List<RegexScript>, scan: ScanOptions,
    story: TavernStory?, turnData: String?, compactBlocks: Map<String, String>
): PromptInput {
    // 重试和重新生成时，路径末尾的用户消息属于本轮，不能再算一次历史。
    val sent = path.lastOrNull()?.takeIf { input.isEmpty() && it.fromUser }
    val history = if (sent == null) path else path.dropLast(1)
    val recent = if (settings.history) history.takeLast(settings.historyLimit) else emptyList()
    return PromptInput(sent?.text ?: input, recent, role, persona,
        books, settings, local, profiles, sent, bookSources, scanDepth, summary, scripts, scan, story, turnData, compactBlocks)
}
