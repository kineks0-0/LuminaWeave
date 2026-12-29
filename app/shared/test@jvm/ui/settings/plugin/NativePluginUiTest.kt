package io.github.kineks0_0.luminaweave.ui.settings.plugin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.enableBuiltIn
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import io.github.kineks0_0.luminaweave.plugins.Galgame
import io.github.kineks0_0.luminaweave.sdk.Dialogue
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPluginsPanel
import io.github.kineks0_0.luminaweave.ui.settings.preset.PresetPage
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class NativePluginUiTest {
    private val back = object : NavigationEventInput() {
        fun press() = dispatchOnBackCompleted()
    }
    private val owner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    }

    @Test fun pluginPopupsAndDetailPagesReturnToTheirOwnParent() {
        val state = AppState(false)
        runBlocking {
            state.restore()
            state.plugins.enableBuiltIn("illustration")
            state.plugins.enableBuiltIn("visual-novel")
            state.plugins.setOverride(state.plugins.enableBuiltIn("mvu"), state.current, true)
            val memory = state.plugins.enableBuiltIn("memory")
            state.plugins.native.select(state.current.id, memory.id)
        }
        state.panel = Panel.Options
        ImageComposeScene(320, 600) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false) { ChatPanel(state, state.panel) { state.panel = it } }
            }
        }.use { scene ->
            var frame = 0L
            fun settle() = repeat(30) { scene.render(frame++ * 16_666_667L).close() }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun find(label: String) = nodes().lastOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            }
            fun click(label: String) {
                assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            settle()
            click("会话插件")
            assertNull(find("自动插图"))
            assertNotNull(find("长期记忆")).config[SemanticsProperties.Text].let { labels ->
                assertEquals(listOf("长期记忆", "已开启"), labels.map { it.text })
            }
            val windows = scene.semanticsOwners.size
            fun open(label: String, expected: String, popups: Int = 0) {
                click(label)
                assertEquals(windows + popups, scene.semanticsOwners.size, label)
                assertNotNull(find(expected), expected)
            }
            open("角色卡诊断", "酒馆兼容设置")
            open("酒馆兼容设置", "启用酒馆兼容")
            open("返回", "酒馆兼容设置")
            open("返回", "会话插件")
            open("MVU", "变量更新")
            open("变量更新", "MVU 变量更新")
            open("返回", "变量更新")
            open("返回", "会话插件")
            open("长期记忆", "跟随全局", 1)
            open("长期记忆", "会话插件")
            open("剧情阅读", "开启", 1)
            open("关闭剧情阅读", "会话插件")
            assertNull(find("开启"))
            open("对话插图", "自动插图", 1)
            open("自动插图", "开启自动插图？", 2)
            assertFalse(state.imageTasks.automatic(state.current))
            open("取消", "自动插图", 1)
            open("插图分组", "添加分组", 1)
            open("添加分组", "分组名称", 1)
            val draft = AnnotatedString("夜景")
            assertTrue(nodes().first { SemanticsActions.SetText in it.config }.config[SemanticsActions.SetText].action!!(draft))
            settle()
            open("绘画提示词", "新建提示词", 2)
            open("新建提示词", "名称", 2)
            back.press()
            settle()
            assertEquals(windows + 2, scene.semanticsOwners.size)
            assertNotNull(find("新建提示词"))
            open("关闭绘画提示词", "分组名称", 1)
            assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.EditableText) == draft })
            open("返回", "添加分组", 1)
            open("返回", "自动插图", 1)
            open("关闭对话插图", "会话插件")
            assertNull(find("自动插图"))
            open("会话记忆", "阶段摘要")
            open("返回", "会话插件")
        }
    }

    @Test fun novelScrollsLongDialogueAboveFixedNavigation() {
        val state = AppState(false)
        runBlocking { state.restore() }
        val chat = state.current
        val session = state.plugins.native.session(Galgame, chat, chat.active, chat.messages.toList())
        val line = Dialogue(1, "雨停了。\n".repeat(40), """{"choices":["出门","等待"]}""", false)
        ImageComposeScene(360, 640) {
            Galgame.Chat(session, 1, { line }, false, { Box(it.fillMaxSize()) }, {}, { _, _ -> }, {}, {}, {})
        }.use { scene ->
            fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            fun text(label: String) = nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
            }
            scene.render(0).close()
            val scroll = nodes().single { SemanticsActions.ScrollBy in it.config }
            val next = text("继续").boundsInRoot
            assertTrue(scroll.boundsInRoot.top >= 640 * .45f)
            assertTrue(scroll.boundsInRoot.bottom <= next.top)
            assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!(0f, 2000f))
            repeat(30) { scene.render((it + 1) * 16_666_667L).close() }
            assertTrue(text("等待").boundsInRoot.height > 0)
            assertEquals(next, text("继续").boundsInRoot)
        }
    }

    @Test fun storyViewsSwitchExclusivelyAndReturnToNormalChat() {
        val state = AppState(false)
        runBlocking {
            state.restore()
            state.plugins.setOverride(state.plugins.enableBuiltIn("visual-novel"), state.current, true)
        }
        ImageComposeScene(360, 640) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                Column { ChatPluginsPanel(state) {} }
            }
        }.use { scene ->
            var frame = 0L
            val modes = mapOf("普通对话" to null, "对白卡片" to ViewSlot.Reply, "视觉小说" to ViewSlot.Chat)
            fun tab(name: String) = scene.semanticsOwners.last().getAllSemanticsNodes(mergingEnabled = true).single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == name } == true
            }
            scene.render(frame++).close()
            assertTrue(tab("剧情阅读").config[SemanticsActions.OnClick].action!!())
            repeat(20) { scene.render(frame++ * 16_666_667L).close() }
            assertTrue(tab("普通对话").config[SemanticsProperties.Selected])
            for (label in listOf("对白卡片", "视觉小说", "对白卡片", "普通对话")) {
                assertTrue(tab(label).config[SemanticsActions.OnClick].action!!())
                repeat(3) { scene.render(frame++ * 16_666_667L).close() }
                assertEquals(modes.getValue(label), state.plugins.selected(state.current)?.slot)
                assertEquals(listOf(label), modes.keys.filter { tab(it).config[SemanticsProperties.Selected] })
            }
        }
    }

    @Test fun additionalChoicesWrapAndRemainClickable() {
        val line = Dialogue(1, "到门口了", """{"choices":["敲门","等候","转身离开"]}""", false)
        var selected = ""
        ImageComposeScene(360, 640) { Galgame.Reply(line, {}) { selected = it } }.use { scene ->
            scene.render(0).close()
            val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            fun choice(text: String) = nodes.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
            }
            val third = choice("转身离开")
            assertTrue(third.boundsInRoot.top >= choice("敲门").boundsInRoot.bottom)
            assertTrue(third.config[SemanticsActions.OnClick].action!!())
            assertEquals("转身离开", selected)
        }
    }

    @Test fun formatEntryOpensOnceAndSettingsAreScopedToPreset() {
        val state = AppState(false)
        val preset = state.library.preset(0)
        ImageComposeScene(390, 840) { PresetPage(state) }.use { scene ->
            var frame = 0L
            fun buttons(label: String): List<SemanticsNode> {
                repeat(8) { scene.render(frame++ * 16_666_667L).close() }
                return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.filter {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
            }
            assertTrue(buttons("主聊天设置").single().config[SemanticsActions.OnClick].action!!())
            assertTrue(buttons("回复格式要求").single().config[SemanticsActions.OnClick].action!!())
            assertEquals(1, buttons("当前会话预览").size)
            val judge = buttons("先判断，再单独提取").single().config
            assertEquals(ToggleableState.On, judge[SemanticsProperties.ToggleableState])
            assertEquals(1, buttons("独立模型").size)
            assertTrue(judge[SemanticsActions.OnClick].action!!())
            assertTrue(buttons("独立模型").isEmpty())
            assertTrue(buttons("独立请求").first().config[SemanticsActions.OnClick].action!!())
            assertEquals(OutputMode.Independent, state.plugins.native.mode(Galgame.id, preset.id))
            assertEquals(OutputMode.Main, state.plugins.native.mode(Galgame.id, "other"))
            assertEquals(1, buttons("独立模型").size)
        }
    }
}
