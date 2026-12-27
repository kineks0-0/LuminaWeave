package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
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
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class NativePluginUiTest {
    @Test fun chatPluginsExpandIndependentlyAndSurviveMemoryNavigation() {
        val state = AppState(false)
        runBlocking {
            state.restore()
            state.plugins.enableBuiltIn("illustration")
            state.plugins.enableBuiltIn("visual-novel")
            val memory = state.plugins.enableBuiltIn("memory")
            state.plugins.native.select(state.current.id, memory.id)
        }
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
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
                assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!.invoke()
                settle()
            }
            settle()
            click("会话插件")
            assertNull(find("自动插图"))
            assertNotNull(find("长期记忆")).config[SemanticsProperties.Text].let { labels ->
                assertEquals(listOf("长期记忆", "已开启"), labels.map { it.text })
            }
            click("剧情阅读")
            click("对话插图")
            assertNotNull(find("自动插图"))
            assertNotNull(find("开启"))
            val scroll = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }
            assertTrue(scroll.any { it.maxValue() > 0f && it.value() == 0f })
            click("会话记忆")
            assertNotNull(find("阶段摘要"))
            click("返回")
            assertNotNull(find("自动插图"))
            assertNotNull(find("开启"))
            click("剧情阅读")
            assertNull(find("开启"))
            assertNotNull(find("自动插图"))
            click("返回")
            click("会话插件")
            assertNull(find("自动插图"))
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
            scroll.config[SemanticsActions.ScrollBy].action!!(0f, 2000f)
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
        ImageComposeScene(360, 640) { Column { ChatPluginsPanel(state) {} } }.use { scene ->
            var frame = 0L
            val modes = mapOf("普通对话" to null, "对白卡片" to ViewSlot.Reply, "视觉小说" to ViewSlot.Chat)
            fun tab(name: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == name } == true
            }
            scene.render(frame++).close()
            tab("剧情阅读").config[SemanticsActions.OnClick].action!!()
            repeat(20) { scene.render(frame++ * 16_666_667L).close() }
            assertTrue(tab("普通对话").config[SemanticsProperties.Selected])
            for (label in listOf("对白卡片", "视觉小说", "对白卡片", "普通对话")) {
                tab(label).config[SemanticsActions.OnClick].action!!()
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
            third.config[SemanticsActions.OnClick].action!!()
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
            buttons("主聊天设置").single().config[SemanticsActions.OnClick].action!!()
            buttons("回复格式要求").single().config[SemanticsActions.OnClick].action!!()
            assertEquals(1, buttons("当前会话预览").size)
            buttons("独立请求").first().config[SemanticsActions.OnClick].action!!()
            assertEquals(OutputMode.Independent, state.plugins.native.mode(Galgame.id, preset.id))
            assertEquals(OutputMode.Main, state.plugins.native.mode(Galgame.id, "other"))
            assertEquals(1, buttons("独立模型").size)
        }
    }
}
