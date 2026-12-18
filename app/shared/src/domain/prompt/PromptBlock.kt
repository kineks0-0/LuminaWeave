package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import kotlin.uuid.Uuid

internal enum class PromptRole(val wire: String, val label: String) {
    System("system", "系统"), Assistant("assistant", "助手"), User("user", "用户")
}

internal data class PromptText(val title: String, val text: String, val id: String = Uuid.random().toString())

internal enum class BlockType(val label: String) {
    Main("主提示词"),
    BeforeCharacter("世界书 · 角色设定前"),
    Character("角色设定"),
    AfterCharacter("世界书 · 角色设定后"),
    Identity("用户设定"),
    Examples("示例对话"),
    Scene("会话场景"),
    Books("世界书 · 默认"),
    Format("回复格式"),
    History("聊天历史"),
    Turn("本轮输入"),
    Text("文本片段")
}

/** 预设只保存组件配置。世界书的三组输出引用同一个匹配组件。 */
internal data class PromptBlock(
    val type: BlockType,
    val enabled: Boolean = true,
    val mainText: String = "",
    val entry: PromptText? = null,
    val role: PromptRole? = null,
    val depth: Int? = null
) {
    constructor(type: BlockType, enabled: Boolean = true, title: String = type.label, text: String) :
        this(type, enabled, if (type == BlockType.Main) text else "",
            if (type == BlockType.Text) PromptText(title, text) else null)

    val title get() = entry?.title ?: type.label
    val text get() = entry?.text ?: mainText
    fun messageRole(compressing: Boolean) = role ?: if (compressing) PromptRole.User else PromptRole.System

    val editable get() = type == BlockType.Main || type == BlockType.Text
    val bookGroup get() = type == BlockType.BeforeCharacter || type == BlockType.AfterCharacter || type == BlockType.Books

    fun step(): PromptStep = when (type) {
        BlockType.Main, BlockType.Text -> PromptComponent(Derivation.Reuse) { input ->
            val body = input.expand(this@PromptBlock)
            if (body.isNotBlank()) {
                val source = if (title == type.label) title else "文本片段 · $title"
                add(PromptPart(messageRole(false).wire, body, source, injection = depth?.let { BookInjection(depth = it) }))
            }
        }
        BlockType.BeforeCharacter -> BookGroup(ChatComponents.worldBooks, BookPosition.BeforeCharacter)
        BlockType.Character -> ChatComponents.character
        BlockType.AfterCharacter -> BookGroup(ChatComponents.worldBooks, BookPosition.AfterCharacter)
        BlockType.Identity -> ChatComponents.identity
        BlockType.Examples -> ChatComponents.examples
        BlockType.Scene -> ChatComponents.scene
        BlockType.Books -> BookGroup(ChatComponents.worldBooks, BookPosition.Default)
        BlockType.Format -> ChatComponents.format
        BlockType.History -> ChatComponents.history
        BlockType.Turn -> ChatComponents.turn
    }
}
