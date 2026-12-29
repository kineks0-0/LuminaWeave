package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.compose.ui.text.AnnotatedString
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlin.test.*
import io.github.kineks0_0.luminaweave.ui.settings.PredictionSettings

class PresetPageTest {
    @Test
    fun predictionNoticesRecoverOnlyTheSelectedOrder() {
        val app = AppState(showWelcome = false)
        val preset = app.current.preset
        val defaults = preset.defaults
        val disabled = defaults.replyBlocks.reversed().map { it.copy(enabled = false) }
        app.updatePreset(preset, defaults.copy(replyBlocks = disabled, suffixBlocks = emptyList()))
        app.predictReply(true)
        app.predictSuffix(true)
        ImageComposeScene(360, 780) { PredictionSettings(app) }.use { scene ->
            var time = 0L
            fun buttons(label: String): List<SemanticsNode> {
                repeat(4) { scene.render(time).close(); time += 16_666_667L }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.filter {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
            }
            assertEquals(2, buttons("恢复默认").size)
            assertTrue(buttons("启用提示词").single().config[SemanticsActions.OnClick].action!!())
            assertEquals(defaults.replyBlocks.reversed(), app.library.settingsFor(preset).replyBlocks)
            assertTrue(app.library.settingsFor(preset).suffixBlocks.isEmpty())
            assertTrue(buttons("恢复默认").single().config[SemanticsActions.OnClick].action!!())
            assertTrue(buttons("恢复默认").isEmpty())
            assertEquals(defaults.suffixBlocks, app.library.settingsFor(preset).suffixBlocks)
            assertTrue(app.library.predictReply && app.library.predictSuffix)
        }
    }

    @Test
    fun bothPredictionOrdersHaveTheirOwnEditor() {
        val app = AppState(showWelcome = false)
        ImageComposeScene(360, 780) { PresetPage(app) }.use { scene ->
            var frame = 0L
            fun node(label: String): SemanticsNode {
                repeat(32) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
            }
            assertTrue(node("输入预测").config[SemanticsActions.OnClick].action!!())
            node("整句预测指令")
            assertTrue(node("输入后预测").config[SemanticsActions.OnClick].action!!())
            node("草稿续写指令")
            node("预测输出要求")
        }
    }

    @Test
    fun expansionScrollsOnlyTheOverflowAndKeepsLongPromptTitlesVisible() {
        for (lines in listOf(1, 6, 30)) {
            val scroll = LazyListState()
            val target = PromptBlock(BlockType.Text, title = "视角", text = "正文\n".repeat(lines).trim())
            val settings = PromptSettings(blocks = listOf(PromptBlock(BlockType.Character), target) + PromptSettings().blocks.drop(3))
            ImageComposeScene(360, 250) {
                PresetBlocks(settings, PresetModule.Chat, scroll, null, {}, {})
            }.use { scene ->
                var frame = 0L
                fun settle() = repeat(30) { scene.render(frame++ * 16_666_667L).close() }
                fun row() = scroll.layoutInfo.visibleItemsInfo.single { it.index == 1 }
                settle()
                val top = row().offset
                assertTrue(scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "视角" } == true
                }.config[SemanticsActions.OnClick].action!!())
                settle()
                val expected = (250 - row().size).coerceIn(0, top)
                assertEquals(expected.toFloat(), row().offset.toFloat(), 1f, "lines=$lines")
            }
        }
    }

    @Test
    fun sortingCommitsOnceAndSearchKeepsTheEditedBlock() {
        val app = AppState(false)
        val preset = app.library.preset(0)
        fun order() = app.library.settingsFor(preset).blocks
        val before = order()
        ImageComposeScene(360, 780) { PresetPage(app) }.use { scene ->
            var frame = 0L
            fun nodes(): List<SemanticsNode> {
                repeat(25) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            }
            fun click(label: String) {
                val node = nodes().last {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
                assertTrue(node.config[SemanticsActions.OnClick].action!!())
            }
            click("排序")
            click("下移主提示词")
            click("取消")
            assertEquals(before, order())
            click("排序")
            click("下移主提示词")
            click("完成")
            assertEquals(before.first(), order()[1])
            click("撤销")
            assertEquals(before, order())
            click("查找提示词")
            assertTrue(nodes().single { SemanticsActions.SetText in it.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("主提示")))
            click("编辑主提示词")
            click("全屏编辑")
            click("{{char}}")
            click("退出全屏")
            click("返回")
            assertEquals("主提示", nodes().single { SemanticsActions.SetText in it.config }
                .config[SemanticsProperties.EditableText].text)
            assertEquals("{{char}}", order().first().text)
        }
    }

    @Test
    fun unfinishedPromptReopensAndPublishesOnce() {
        val app = AppState(false)
        val preset = app.library.preset(0)
        fun settings() = app.library.settingsFor(preset)
        val previous = List(12) { PromptDraft(PresetModule.Chat, "draft-$it", "草稿 $it", "", PromptRole.System) }
        app.updatePreset(preset, settings().copy(drafts = previous))
        ImageComposeScene(320, 710) { PresetPage(app) }.use { scene ->
            var frame = 0L
            fun item(label: String): SemanticsNode {
                repeat(26) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.last {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
            }
            fun click(label: String) = item(label).config[SemanticsActions.OnClick].action!!()
            click("添加提示词")
            click("新建提示词")
            assertTrue(item("提示词名称").config[SemanticsActions.SetText].action!!(AnnotatedString("视角")))
            click("返回")
            click("编辑视角")
            assertEquals("视角", settings().drafts.last().title)
            click("用户")
            assertTrue(item("提示词正文").config[SemanticsActions.SetText].action!!(AnnotatedString("第三人称")))
            click("返回")
            item("编辑视角")
            assertEquals(previous, settings().drafts)
            val added = settings().blocks.single { it.title == "视角" }
            assertEquals("第三人称", added.text)
            assertEquals("用户", added.role?.label)
        }
    }

    @Test
    fun changingDefaultKeepsTheEditorAndPendingUndo() {
        val app = AppState(showWelcome = false)
        ImageComposeScene(360, 780) { PresetPage(app) }.use { scene ->
            var time = 0L
            fun settle() = repeat(32) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun SemanticsNode.has(label: String) =
                config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                    config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            fun click(node: SemanticsNode) {
                assertTrue(node.config[SemanticsActions.OnClick].action!!())
                settle()
            }

            settle()
            val usage = "${app.chats.size} 个会话使用"
            assertFalse(nodes().any { it.has(usage) })
            click(nodes().single { it.has("主聊天设置") })
            click(nodes().single { it.has("启用世界书") })
            click(nodes().single { it.has("关闭设置") })
            assertFalse(app.library.settingsFor(PromptPreset.Standard).worldBooks)
            click(nodes().single { it.has("标准") })
            assertTrue(nodes().any { it.has(usage) })
            click(nodes().single { it.has("管理预设 · 精简") })
            assertTrue(nodes().any { it.has("导出预设") })
            click(nodes().single { it.has("设为新会话默认") })
            assertEquals(PromptPreset.Light, app.library.preset(0))
            assertTrue(nodes().single { it.has(usage) }.config[SemanticsProperties.Selected])
            click(nodes().single { it.has(usage) })
            click(nodes().single { it.has("撤销") })
            assertTrue(app.library.settingsFor(PromptPreset.Standard).worldBooks)
            assertEquals(PromptPreset.Standard, app.current.preset)
        }
    }
}
