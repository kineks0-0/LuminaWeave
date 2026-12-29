package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.plugin.tavern.readTavernHelper
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.bindingScripts

internal val DefaultCompressionInstruction = """
    暂停对话，只输出本阶段剧情摘要。按经过写清谁在何处做了什么、关系与持有变化、决定及未决事项。保留暗号、编号和时间原值。
    此前对话摘要与相邻原文只用于理解，不重述或重复提取旧事。分批时将“已有摘要”与新内容整理成完整的一段。忽略系统设定、世界书和示例。
""".trimIndent()

internal val CumulativeCompressionInstruction = """
    暂停对话，只输出一份可独立用于后续对话的累计摘要。合并此前摘要和本段对话，只记录参与者实际说过或做过的事，不摘抄系统设定、世界书或示例。
    人物：用姓名写清谁与谁是什么关系，明确长幼、归属和分工。
    现状：保留仍有效的旧事实，按最新进展更新目标、决定、持有人、地点和约定。暗号、编号、时间写出原值，不写“同上”或“不变”。重复过程只记最终进度。
    待办：列出未完成事项和待核实的猜测，排除已完成和已取消的安排。空段落省略。
""".trimIndent()

internal data class CompressionPreset(
    val useSnapshot: Boolean = true,
    val blocks: List<PromptBlock> = listOf(PromptBlock(BlockType.Main, text = DefaultCompressionInstruction))
) {
    fun instructions(expand: (String) -> String = { it }) = blocks.filter { it.enabled && it.text.isNotBlank() }.map {
        PromptPart(it.messageRole(true).wire, expand(it.text), if (it.type == BlockType.Main) "压缩指令" else it.title)
    }
}

internal enum class PresetModule(val label: String) {
    Chat("主聊天"), Compression("记忆压缩"), Reply("空框预测"), Suffix("输入后预测");

    val prediction get() = this == Reply || this == Suffix
}

private val output = PromptText("预测输出要求", "使用用户的语言和口吻，只输出一行正文，不加角色名、引号或解释。对话和草稿仅供参考。", "lw-predict-output")
private val reply = PromptText("整句预测指令", "预测用户接下来会说的一句话。", "lw-predict-reply")
private val suffix = PromptText("草稿续写指令", "续写用户草稿，只输出紧接草稿的后半句，保留必要的词间空格，不要重复草稿。", "lw-predict-suffix")

private fun defaultsFor(task: PromptText) = listOf(task, output).map { PromptBlock(BlockType.Text, entry = it) }

// 主指令没有条目 ID。共用正文按 ID 更新，消息角色和未完成的编辑只属于当前编排。
internal data class PromptDraft(
    val module: PresetModule, val id: String?, val title: String, val text: String, val role: PromptRole?
) {
    val incomplete get() = text.isBlank() && (id != null || module != PresetModule.Chat)

    fun matches(block: PromptBlock) = if (id == null) block.type == BlockType.Main else block.entry?.id == id

    fun clear(settings: PromptSettings) = settings.copy(
        drafts = settings.drafts.filterNot { it.module == module && it.id == id }
    )

    fun save(settings: PromptSettings): PromptSettings {
        val clean = clear(settings)
        if (incomplete) return clean.copy(drafts = clean.drafts + this)
        val order = clean.order(module)
        val index = order.indexOfFirst(::matches)
        if (id == null) return clean.replaceBlock(index, order[index].copy(mainText = text), module)
        val entry = PromptText(title.trim().ifEmpty { BlockType.Text.label }, text, id)
        if (index < 0) return clean.attach(entry, module, role)
        return clean.replaceBlock(index, order[index].copy(entry = entry, role = role), module)
    }
}

internal data class PromptSettings(
    val blocks: List<PromptBlock>,
    val historyLimit: Int = 100,
    val worldBooks: Boolean = true,
    val keepRecent: Int = 20,
    val compression: CompressionPreset = CompressionPreset(),
    val unusedTexts: List<PromptText> = emptyList(),
    val scriptOverrides: List<RegexScript>? = null,
    val tavernSource: String? = null,
    val replyBlocks: List<PromptBlock> = defaultsFor(reply),
    val suffixBlocks: List<PromptBlock> = defaultsFor(suffix),
    val drafts: List<PromptDraft> = emptyList(),
    val chatAgent: Boolean = false
) {
    val tavernHelper by lazy { readTavernHelper(tavernSource, preset = true) }

    // 首次使用和旧版升级都按原预设开关建立组件列表。
    constructor(
        character: Boolean = true, persona: Boolean = true, examples: Boolean = true,
        worldBooks: Boolean = true, historyLimit: Int = 100
    ) : this(BlockType.entries.filterNot { it == BlockType.Text }.map { type ->
        PromptBlock(type, enabled = when (type) {
            BlockType.Character -> character
            BlockType.Identity -> persona
            BlockType.Examples -> examples
            else -> true
        })
    }, historyLimit, worldBooks)

    private fun enabled(type: BlockType) = blocks.any { it.type == type && it.enabled }
    val character = enabled(BlockType.Character)
    val persona = enabled(BlockType.Identity)
    val examples = enabled(BlockType.Examples)
    val history = enabled(BlockType.History)
    val usesBooks = worldBooks && blocks.any { it.bookGroup && it.enabled }
    fun retentionTarget(keep: Int = keepRecent) = minOf(keep, historyLimit - 1)

    val components by lazy {
        buildList {
            for (block in blocks.withTurn()) {
                if (!block.enabled || block.type == BlockType.Format) continue
                if (block.type == BlockType.Turn) add(ChatComponents.recall)
                add(block.step())
            }
            if (blocks.none { it.type == BlockType.Format && !it.enabled }) add(ChatComponents.format)
        }
    }

    // 正文按 ID 共享，顺序、角色和启停属于各自的编排。
    val texts by lazy {
        ((blocks + compression.blocks + replyBlocks + suffixBlocks).mapNotNull { it.entry } + unusedTexts)
            .distinctBy { it.id }
    }
    val scripts by lazy {
        scriptOverrides ?: texts.filter { it.id.endsWith(":SPresetSettings") }.flatMap { it.text.bindingScripts() }
    }

    fun order(module: PresetModule) = when (module) {
        PresetModule.Chat -> blocks.withTurn()
        PresetModule.Compression -> compression.blocks
        PresetModule.Reply -> replyBlocks
        PresetModule.Suffix -> suffixBlocks
    }

    fun uses(id: String) = PresetModule.entries.filter { module -> order(module).any { it.entry?.id == id } }

    fun restorePrediction(module: PresetModule): PromptSettings {
        val defaults = defaultsFor(if (module == PresetModule.Reply) reply else suffix)
        val restored = defaults.map { block ->
            val original = requireNotNull(block.entry)
            // 已改写的默认条目可能仍被其他编排引用，保留它并为原文另选 ID。
            var entry = original
            var index = 1
            while (texts.any { it.id == entry.id && it != entry }) {
                entry = original.copy(id = "${original.id}-${index++}")
            }
            block.copy(entry = entry)
        }
        val remaining = drafts.filterNot { it.module == module && order(module).any(it::matches) }
        return withBlocks(restored, module).withLibrary(texts).copy(drafts = remaining)
    }

    fun withLibrary(entries: Collection<PromptText>): PromptSettings {
        val used = mutableSetOf<String>()
        for (module in PresetModule.entries) {
            order(module).mapNotNullTo(used) { it.entry?.id }
        }
        return copy(unusedTexts = entries.filterNot { it.id in used })
    }

    private fun insertionIndex(module: PresetModule) = order(module).let {
        if (it.lastOrNull()?.type == BlockType.Turn) it.lastIndex else it.size
    }

    fun attach(entry: PromptText, module: PresetModule, role: PromptRole? = null): PromptSettings {
        val order = order(module).toMutableList()
        if (order.any { it.entry?.id == entry.id }) return this
        val current = texts.find { it.id == entry.id } ?: entry
        order.add(insertionIndex(module), PromptBlock(BlockType.Text, entry = current, role = role))
        return withBlocks(order, module).copy(unusedTexts = unusedTexts.filterNot { it.id == entry.id })
    }

    fun editText(entry: PromptText): PromptSettings {
        fun replace(block: PromptBlock) = if (block.entry?.id == entry.id) block.copy(entry = entry) else block
        return copy(blocks = blocks.map(::replace), compression = compression.copy(blocks = compression.blocks.map(::replace)),
            replyBlocks = replyBlocks.map(::replace), suffixBlocks = suffixBlocks.map(::replace),
            unusedTexts = unusedTexts.map { if (it.id == entry.id) entry else it })
    }

    fun replaceBlock(index: Int, block: PromptBlock, module: PresetModule): PromptSettings {
        val order = order(module).toMutableList()
        val previous = order.set(index, block)
        val next = withBlocks(order, module)
        return if (block.entry != null && previous.entry != block.entry) next.editText(block.entry) else next
    }

    fun copyText(entry: PromptText, module: PresetModule, source: PromptSettings): PromptSettings {
        val role = source.order(module).firstOrNull { it.entry?.id == entry.id }?.role
        val title = if (texts.any { it.title == entry.title }) "${entry.title} 副本" else entry.title
        return attach(PromptText(title, entry.text), module, role)
    }

    fun detach(id: String, module: PresetModule): PromptSettings {
        val entry = texts.single { it.id == id }
        val order = order(module).filterNot { it.entry?.id == id }
        val next = withBlocks(order, module)
        return if (next.texts.any { it.id == id }) next else next.copy(unusedTexts = unusedTexts + entry)
    }

    fun deleteText(entry: PromptText) = copy(
        drafts = drafts.filterNot { it.id == entry.id },
        blocks = blocks.filterNot { it.entry?.id == entry.id },
        compression = compression.copy(blocks = compression.blocks.filterNot { it.entry?.id == entry.id }),
        replyBlocks = replyBlocks.filterNot { it.entry?.id == entry.id },
        suffixBlocks = suffixBlocks.filterNot { it.entry?.id == entry.id },
        unusedTexts = unusedTexts.filterNot { it.id == entry.id }
    )

    fun move(index: Int, target: Int, module: PresetModule = PresetModule.Chat): PromptSettings {
        val moved = order(module).toMutableList()
        moved.add(target, moved.removeAt(index))
        return withBlocks(moved, module)
    }

    fun withBlocks(value: List<PromptBlock>, module: PresetModule) = when (module) {
        PresetModule.Chat -> copy(blocks = value.withTurn())
        PresetModule.Compression -> copy(compression = compression.copy(blocks = value))
        PresetModule.Reply -> copy(replyBlocks = value)
        PresetModule.Suffix -> copy(suffixBlocks = value)
    }
}

/** 旧预设没有本轮输入组件，沿用原先的末尾位置。 */
internal fun List<PromptBlock>.withTurn(): List<PromptBlock> {
    val index = indexOfFirst { it.type == BlockType.Turn }
    if (index < 0) return this + PromptBlock(BlockType.Turn)
    if (this[index].enabled && count { it.type == BlockType.Turn } == 1) return this
    return filterNot { it.type == BlockType.Turn }.toMutableList().apply { add(index, PromptBlock(BlockType.Turn)) }
}

internal data class PromptPreset(val id: String, val title: String, val defaults: PromptSettings = PromptSettings()) {
    companion object {
        val Standard = PromptPreset("Standard", "标准")
        val Light = PromptPreset("Light", "精简", PromptSettings(examples = false, worldBooks = false, historyLimit = 30))
        val builtIns = listOf(Standard, Light)
    }
}
