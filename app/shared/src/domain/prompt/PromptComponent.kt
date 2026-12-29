package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.applyScripts
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.compactText
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.DefaultScanDepth
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook

/** 独立请求默认没有会话资料。组件读同一份输入，不能把前一段输出当作聊天历史。 */
internal data class PromptInput(
    val turn: String = "",
    val history: List<ChatMessage> = emptyList(),
    val role: Role? = null,
    val persona: Persona? = null,
    val books: List<WorldBook> = emptyList(),
    val settings: PromptSettings = PromptSettings(),
    val local: LocalPrompt? = null,
    val profiles: Map<String, Persona> = emptyMap(),
    val sent: ChatMessage? = null,
    val bookSources: Map<String, String> = emptyMap(),
    val scanDepth: Int = DefaultScanDepth,
    val summary: List<PromptPart>? = null,
    val scripts: List<RegexScript> = settings.scripts + role?.scripts.orEmpty(),
    val scan: ScanOptions = ScanOptions(),
    val story: TavernStory? = null,
    val turnData: String? = null,
    val compactBlocks: Map<String, String> = emptyMap(),
    val compactHistory: Boolean = false
) {
    val user get() = persona?.takeIf { settings.persona }

    // 一次合成内，世界书和聊天组件共用同一份提示词文本。派生输入改变历史或规则时重新计算。
    val promptTurn by lazy { scripts.applyScripts(story?.expand(turn) ?: turn, Target.User, 0, expand = ::expand) }
    val promptHistory by lazy {
        val offset = if (turn.isBlank()) 0 else 1
        object : AbstractList<String>() {
            private val cache = arrayOfNulls<String>(history.size)
            override val size get() = cache.size

            override fun get(index: Int): String = synchronized(cache) {
                cache[index] ?: run {
                    val message = history[index]
                    val text = promptText(message, history.lastIndex - index + offset)
                    if (compactHistory) compactText(message, text, compactBlocks) else text
                }.also { cache[index] = it }
            }
        }
    }

    fun promptText(message: ChatMessage, depth: Int): String {
        val target = if (message.fromUser) Target.User else Target.Reply
        val body = story?.text(message) ?: message.text
        val result = message.promptFilter.apply(body, target, depth, scripts) {
            expandNames(story?.expand(it, message) ?: it, role?.title ?: "角色", user?.name)
        }
        return if (story == null) result else story.expandTyped(story.clean(message, result), message)
    }

    fun expand(text: String) = expandNames(story?.expand(text) ?: text,
        role?.title?.takeIf { settings.character } ?: "角色", user?.name)

    private val tavernTexts by lazy { renderTavernTexts() }

    fun expand(block: PromptBlock): String {
        val entry = block.entry
        return if (entry != null && entry.isTavern) tavernTexts[entry.id].orEmpty() else expand(block.text)
    }

    fun speaker(message: ChatMessage) = if (message.fromUser) {
        message.senderId?.let { profiles[it]?.name }.orEmpty()
    } else role?.title.orEmpty()
}

internal enum class Derivation { Reuse, Recalculate }

/** 预设可排列整个组件，也可以分别放置同一个世界书组件的各组结果。 */
internal sealed interface PromptStep {
    val component: PromptComponent
}

internal data class BookGroup(override val component: PromptComponent, val position: BookPosition) : PromptStep

/** 组件实例作为编排标识。同一实例可在派生时复用，新实例始终计算自己的结果。 */
internal class PromptComponent(
    val derivation: Derivation = Derivation.Recalculate,
    private val render: PromptOutput.(PromptInput) -> Unit
) : PromptStep {
    override val component get() = this

    fun evaluate(input: PromptInput, debug: Boolean = false): PromptResult {
        val output = PromptOutput(debug)
        output.render(input)
        return output.result()
    }
}

/** 组件只记录自身的消息位置。最终排列、合并后再换算为预览位置。 */
internal class PromptOutput(val debug: Boolean) {
    private val parts = mutableListOf<PromptPart>()
    private val traces = if (debug) mutableListOf<PromptTrace>() else null
    private val positions = mutableMapOf<Int, BookPosition>()

    fun add(part: PromptPart, reason: String = "合成", input: String = part.text, position: BookPosition = BookPosition.Default) {
        if (position != BookPosition.Default) positions[parts.size] = position
        traces?.add(PromptTrace(part.source, reason, input, parts.size))
        parts.add(part)
    }

    fun skip(source: String, reason: String, input: String = "") {
        traces?.add(PromptTrace(source, reason, input, null))
    }

    fun result() = PromptResult(parts, traces.orEmpty(), positions)
}
