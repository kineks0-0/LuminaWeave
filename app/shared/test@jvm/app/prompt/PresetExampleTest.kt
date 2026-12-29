package io.github.kineks0_0.luminaweave.app.prompt

import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.components.promptSourceColor
import io.github.kineks0_0.luminaweave.ui.settings.preset.PresetExample
import kotlin.test.*

class PresetExampleTest {
    private val settings = PromptSettings()

    @Test
    fun sourceColorsFollowTheComponentAcrossPreviewAndPreset() {
        val books = promptSourceColor(BlockType.Books.label)
        val history = promptSourceColor(BlockType.History.label)
        assertNotEquals(books, history)
        assertEquals(books, promptSourceColor("世界书（全局、角色） · 港城 · 场景"))
        assertEquals(history, promptSourceColor("消息 42"))
        assertEquals(history, promptSourceColor("待压缩内容"))
        assertNotEquals(history, promptSourceColor("本轮输入"))
        assertEquals(promptSourceColor(BlockType.Text.label), promptSourceColor("文本片段 · 世界书 · 场景"))
        val sources = PresetExample.chat(settings.copy(worldBooks = false)).fragments().map { it.source }
        assertEquals(listOf("角色设定", "用户设定"), sources.take(2))
        assertNotEquals(promptSourceColor(sources[0]), promptSourceColor(sources[1]))
    }

    @Test
    fun chatFollowsBlockOrderAndWorldBookSwitch() {
        val custom = PromptBlock(BlockType.Text, text = "{{user}}与{{char}}")
        val edited = settings.copy(blocks = settings.blocks + custom).move(settings.blocks.size, 0)
        val chat = PresetExample.chat(edited)
        assertEquals("小雨与潮汐", chat.first().text)
        assertEquals(listOf("本轮输入", "扩展示例 · 回复格式"), chat.takeLast(2).map { it.source })
        assertEquals(3, chat.count { it.source.startsWith("世界书") })
        val paused = PresetExample.chat(edited.copy(worldBooks = false))
        // 移除世界书后相邻的角色与身份会合并为一条系统消息，仍保留原来的片段顺序。
        assertEquals(chat.fragments().map { it.source }.filterNot { it.startsWith("世界书") },
            paused.fragments().map { it.source })
        assertTrue(paused.any { it.source == "角色与身份" })
    }

    @Test
    fun modelInputKeepsMessageBoundariesSeparateFromNamesAndSources() {
        val parts = PresetExample.chat(settings.copy(worldBooks = false))
        assertEquals("系统", parts.first().label)
        assertEquals("system", parts.first().role)
        assertEquals(2, parts.first().origins.size)
        assertContains(parts.first().text, "\n用户身份：小雨。")
        val turns = parts.filter { it.dialogue }
        assertEquals(listOf("user", "assistant", "user"), turns.map { it.role })
        assertEquals(listOf("用户 · 小雨", "助手 · 潮汐", "用户 · 小雨"), turns.map { it.label })
        assertEquals(listOf("我们在哪里见？", "七点，钟楼下。", "船票带了吗？"), turns.map { it.text })
    }

    @Test
    fun snapshotEndsAtCoverageAndInstructionsUseTheirOwnOrder() {
        val extra = PromptBlock(BlockType.Text, text = "记住 {{char}} 的承诺")
        val layout = settings.withBlocks(settings.compression.blocks + extra, PresetModule.Compression).move(1, 0, PresetModule.Compression)
        val example = PresetExample.compression(layout)
        assertEquals(100, example.total)
        assertEquals(80, example.covered)
        assertEquals("消息 80", example.snapshot.last().source)
        assertEquals(80, example.snapshot.count { it.role != "system" })
        assertEquals(example.snapshot + example.instructions, example.modelInput)
        assertEquals(2, example.snapshot.count { it.source.startsWith("世界书") })
        assertTrue(example.snapshot.none { it.text.contains("出示船票") })
        val full = PresetExample.compression(layout.copy(keepRecent = 0))
        assertTrue(full.snapshot.any { it.text.contains("出示船票") })
        assertEquals("记住 潮汐 的承诺", example.instructions.first().text)
        assertEquals("压缩指令", example.instructions.last().source)
        val independent = PresetExample.compression(layout.copy(compression = layout.compression.copy(useSnapshot = false)))
        assertTrue(independent.snapshot.isEmpty())
        assertEquals(80 + independent.instructions.size, independent.modelInput.size)
        assertTrue(independent.modelInput.all { it.role == "user" })
        assertEquals(listOf("用户\n第 1 条原文", "角色\n第 2 条原文"), independent.modelInput.take(2).map { it.text })
        assertEquals(independent.instructions, independent.modelInput.takeLast(2))
        assertEquals(example.instructions, independent.instructions)
        assertEquals(example.covered, independent.covered)
    }

    @Test
    fun historyLimitsAndDisabledComponentsAreReflectedInPreview() {
        val small = settings.copy(historyLimit = 4)
        assertEquals("角色\n两张都在。", PresetExample.compression(settings.copy(historyLimit = 1)).modelInput.first().text)
        assertEquals(1, PresetExample.compression(small).covered)
        assertEquals(4, PresetExample.compression(small.copy(keepRecent = 0)).covered)
        val disabled = settings.copy(blocks = settings.blocks.filterNot { it.type == BlockType.History })
        assertEquals(0, PresetExample.compression(disabled).covered)
        assertTrue(PresetExample.compression(disabled).modelInput.isEmpty())
        assertTrue(PresetExample.compression(settings.withBlocks(emptyList(), PresetModule.Compression)).instructions.isEmpty())
    }
}
