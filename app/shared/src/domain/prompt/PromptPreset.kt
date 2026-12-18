package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.bindingScripts

internal val DefaultCompressionInstruction = """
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

internal data class PromptSettings(
    val blocks: List<PromptBlock>,
    val historyLimit: Int = 100,
    val worldBooks: Boolean = true,
    val keepRecent: Int = 20,
    val compression: CompressionPreset = CompressionPreset(),
    val unusedTexts: List<PromptText> = emptyList(),
    val scriptOverrides: List<RegexScript>? = null,
    val tavernSource: String? = null
) {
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

    val components by lazy { blocks.withTurn().filter { it.enabled }.map { it.step() } }

    // 两个模块引用同一份正文，顺序、角色和启停属于各自的编排。
    val texts = ((blocks + compression.blocks).mapNotNull { it.entry } + unusedTexts).distinctBy { it.id }
    val scripts by lazy {
        scriptOverrides ?: texts.filter { it.id.endsWith(":SPresetSettings") }.flatMap { it.text.bindingScripts() }
    }
    fun order(compressing: Boolean) = if (compressing) compression.blocks else blocks.withTurn()

    fun insertionIndex(compressing: Boolean) = order(compressing).let {
        if (it.lastOrNull()?.type == BlockType.Turn) it.lastIndex else it.size
    }

    fun attach(entry: PromptText, compressing: Boolean, role: PromptRole? = null): PromptSettings {
        val order = order(compressing).toMutableList()
        if (order.any { it.entry?.id == entry.id }) return this
        val current = texts.find { it.id == entry.id } ?: entry
        order.add(insertionIndex(compressing), PromptBlock(BlockType.Text, entry = current, role = role))
        return withBlocks(order, compressing).copy(unusedTexts = unusedTexts.filterNot { it.id == entry.id })
    }

    fun editText(entry: PromptText): PromptSettings {
        fun replace(block: PromptBlock) = if (block.entry?.id == entry.id) block.copy(entry = entry) else block
        return copy(blocks = blocks.map(::replace), compression = compression.copy(blocks = compression.blocks.map(::replace)),
            unusedTexts = unusedTexts.map { if (it.id == entry.id) entry else it })
    }

    fun replaceBlock(index: Int, block: PromptBlock, compressing: Boolean): PromptSettings {
        val order = order(compressing).toMutableList()
        val previous = order.set(index, block)
        val next = withBlocks(order, compressing)
        return if (block.entry != null && previous.entry != block.entry) next.editText(block.entry) else next
    }

    fun copyText(entry: PromptText, compressing: Boolean, source: PromptSettings): PromptSettings {
        val role = source.order(compressing).firstOrNull { it.entry?.id == entry.id }?.role
        val title = if (texts.any { it.title == entry.title }) "${entry.title} 副本" else entry.title
        return attach(PromptText(title, entry.text), compressing, role)
    }

    fun detach(id: String, compressing: Boolean): PromptSettings {
        val entry = texts.single { it.id == id }
        val order = order(compressing).filterNot { it.entry?.id == id }
        val next = withBlocks(order, compressing)
        return if (next.texts.any { it.id == id }) next else next.copy(unusedTexts = unusedTexts + entry)
    }

    fun deleteText(entry: PromptText) = copy(
        blocks = blocks.filterNot { it.entry?.id == entry.id },
        compression = compression.copy(blocks = compression.blocks.filterNot { it.entry?.id == entry.id }),
        unusedTexts = unusedTexts.filterNot { it.id == entry.id }
    )

    fun move(index: Int, target: Int, compressing: Boolean = false): PromptSettings {
        val moved = order(compressing).toMutableList()
        moved.add(target, moved.removeAt(index))
        return withBlocks(moved, compressing)
    }

    fun withBlocks(value: List<PromptBlock>, compressing: Boolean) =
        if (compressing) copy(compression = compression.copy(blocks = value)) else copy(blocks = value.withTurn())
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
