package io.github.kineks0_0.luminaweave.ui.settings.appearance

import androidx.compose.material3.Text
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.backup.preferenceModule
import io.github.kineks0_0.luminaweave.ui.chat.components.message.webParagraph
import io.github.kineks0_0.luminaweave.ui.render.*
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.display.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.test.*

class AppearanceSettingsTest {
    private val style = AppearanceSettings(
        seed = 0xff7355bc.toInt(),
        light = mapOf(Paint.Mine to Color.Black.toArgb(), Paint.Send to Color.Red.toArgb()),
        dark = mapOf(Paint.ReplyText to Color.Yellow.toArgb(), Paint.SendIcon to Color.Blue.toArgb()),
        myType = Typesetting(23, 145, 4, 14), replyType = Typesetting(16, 0, 1, 7),
        reply = Bubble(true, 76, 14, 12, 8, 55), follow = Follow.Assistant, gap = 9, wrapWeb = true
    )

    @Test
    fun preferencesSurviveRestartAndReset() = withEmptyDatabase { path ->
        assertTrue(style.preferences().keys.all { preferenceModule(it) == "display" })
        reopen(path) {
            assertEquals(AppearanceSettings(), it.styles)
            it.changeStyles(style)
        }
        val out = ByteArrayOutputStream()
        reopen(path) {
            assertEquals(style, it.styles)
            val display = it.backupOptions().getValue(BackupGroup.Preferences).filterKeys { key -> key == "display" }
            assertTrue(it.exportData(mapOf(BackupGroup.Preferences to display), out))
            it.changeStyles(AppearanceSettings())
        }
        reopen(path) {
            assertEquals(AppearanceSettings(), it.styles)
            val backup = DataBackup { out.toByteArray().inputStream() }
            assertTrue(it.importData(backup, backup.options))
        }
        reopen(path) { assertEquals(style, it.styles) }
    }

    @Test
    fun defaultChatColors() {
        for (night in listOf(false, true)) {
            val colors = StyleColors(AppearanceSettings(), night)
            assertEquals(Color(0xff3267cb), colors.bubble(true))
            assertEquals(Color(0xff3267cb), colors.send)
            assertEquals(Color.White, colors.sendIcon)
            assertEquals(Color.White, colors.text(true))
        }
    }

    @Test
    fun overridesRespectModeAndCompositedBackground() {
        val custom = style.copy(light = mapOf(Paint.Panel to Color.Black.toArgb()))
        assertEquals(Color.Black, StyleColors(custom, false).composer)
        assertEquals(StyleColors(custom, true).panel, StyleColors(custom, true).composer)
        val day = StyleColors(style, false)
        val night = StyleColors(style, true)
        assertEquals(Color.White, day.text(true))
        assertEquals(Color.Red, day.send)
        assertEquals(day.send.foreground(), day.sendIcon)
        assertEquals(Color.Blue, night.sendIcon)
        assertEquals(night.button, night.send)
        assertEquals(Color.Yellow, night.text(false))
        assertNotEquals(night.text(false), day.text(false))
        val clear = StyleColors(style.copy(mine = style.mine.copy(opacity = 0)), false)
        assertEquals(clear.page, clear.background(true))
        assertTrue(clear.text(true).contrast(clear.page) >= 4.5f)
        assertNotEquals(day.text(true), clear.text(true))
    }

    @Test
    fun followUsesTheWholeTypesettingAndKeepsIndependentBubbles() {
        assertEquals(style.myType, style.type(false))
        val reversed = style.copy(follow = Follow.User)
        assertEquals(style.replyType, reversed.type(true))
        val colors = StyleColors(reversed, false)
        assertEquals(colors.message(false).lineHeight, colors.message(true).lineHeight)
        assertEquals(style.replyType, style.copy(follow = Follow.Separate).type(false))
        assertNotEquals(style.webLayout(), reversed.webLayout())
        assertEquals(style.webLayout(), style.copy(seed = 0).webLayout())
        assertFalse(style.copy(reply = style.reply.copy(enabled = false)).wrapReply)
        assertTrue(style.wrapReply)
    }

    @Test
    fun onlyWrappedWebPagesUseBubbleWidthAndInsets() {
        fun width(enabled: Boolean, wrap: Boolean): Int {
            var actual = 0
            val settings = style.copy(reply = Bubble(enabled, 75), wrapWeb = wrap)
            ImageComposeScene(360, 480) {
                LuminaTheme(false, settings) {
                    Box(Modifier.width(360.dp)) {
                        Box(Modifier.webReply().fillMaxWidth().onSizeChanged { actual = it.width })
                    }
                }
            }.use { it.render(0L).close() }
            return actual
        }
        assertEquals(352, width(false, true))
        assertEquals(352, width(true, false))
        assertEquals(236, width(true, true))
    }

    @Test
    fun insertingWebPageKeepsIndependentBubblePositionAndWidth() {
        val settings = style.copy(wrapWeb = false)
        var plain: Pair<Float, Int>? = null
        var mixed: Pair<Float, Int>? = null
        ImageComposeScene(360, 480) {
            LuminaTheme(false, settings) {
                Box(Modifier.width(360.dp)) {
                    Box(Modifier.replyBubble().fillMaxWidth().onGloballyPositioned {
                        plain = it.positionInRoot().x to it.size.width
                    })
                    Box(Modifier.webReply().fillMaxWidth()) {
                        Box(webParagraph(null).fillMaxWidth().onGloballyPositioned {
                            mixed = it.positionInRoot().x to it.size.width
                        })
                    }
                }
            }
        }.use { it.render(0L).close() }
        assertNotNull(plain)
        assertEquals(plain, mixed)
    }

    @Test
    fun spacingChangesOnlyTheBlankLine() {
        val text = "one\nline\n\nnext"
        val blocks = messageBlocks("a\n\nb\n\n\nc\nend", true)
        assertEquals(listOf("a", "\nb", "\n\nc\nend"), blocks)
        var normal = 0
        var extra = 0
        ImageComposeScene(360, 360) {
            Text(text, style = TypeScale.Large, onTextLayout = { normal = it.size.height })
            CompositionLocalProvider(LocalParagraphGap provides 20) {
                ParagraphText(text, Modifier.onSizeChanged { extra = it.height }, TypeScale.Large)
            }
        }.use { it.render(0L).close() }
        assertEquals(20, extra - normal, "normal=$normal extra=$extra")
    }

    private fun withColorPage(check: (AppState, (String) -> Unit) -> Unit) {
        val state = sampleState()
        ImageComposeScene(360, 780) { LuminaTheme(false, state.styles) { ColorPage(state) } }.use { scene ->
            var time = 0L
            fun settle() = repeat(18) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun click(text: String) {
                val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                assertTrue(nodes.last { node ->
                    SemanticsActions.OnClick in node.config &&
                        (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true ||
                            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true)
                }.config[SemanticsActions.OnClick].action!!())
                settle()
            }
            settle()
            check(state, ::click)
        }
    }

    @Test
    fun bubbleColorsAreSharedWithChatStyleWithoutEnablingBubbles() = withColorPage { state, click ->
        click("深色")
        click("我的气泡")
        click("#7355BC")
        click("完成")
        click("回复气泡（已关闭）")
        click("#008479")
        click("完成")
        assertFalse(state.styles.reply.enabled)
        assertEquals(0xff7355bc.toInt(), state.styles.dark[Paint.Mine])
        assertEquals(0xff008479.toInt(), state.styles.dark[Paint.Reply])
        click("在「聊天外观」中设置气泡开关、圆角和间距")
        click("AI 回复")
        click("显示气泡")
        click("气泡颜色")
        click("#3267CB")
        click("完成")
        assertEquals(0xff3267cb.toInt(), state.styles.dark[Paint.Reply])
        click("返回")
        click("回复气泡")
        click("恢复自动")
        assertNull(state.styles.dark[Paint.Reply])
        assertTrue(state.styles.light.isEmpty())
        click("重置")
        assertTrue(state.styles.dark.isEmpty())
        assertTrue(state.styles.reply.enabled)
    }

    @Test
    fun changingDaytimeSendColorDoesNotChangeNight() = withColorPage { state, click ->
        click("主题色")
        click("#7355BC")
        click("完成")
        click("发送按钮")
        click("#008479")
        click("完成")
        click("发送图标")
        click("#101010")
        click("完成")
        assertEquals(0xff008479.toInt(), state.styles.light[Paint.Send])
        assertEquals(0xff101010.toInt(), state.styles.light[Paint.SendIcon])
        click("深色")
        assertEquals(0xff7355bc.toInt(), state.styles.seed)
        assertNull(state.styles.dark[Paint.Send])
        assertNull(state.styles.dark[Paint.SendIcon])
        assertEquals(Appearance.System, state.appearance)
        click("浅色")
        click("发送图标")
        click("恢复自动")
        assertNull(state.styles.light[Paint.SendIcon])
        assertEquals(0xff008479.toInt(), state.styles.light[Paint.Send])
        assertEquals(Color.White, StyleColors(state.styles, false).sendIcon)
    }

    @Test
    fun bubbleAndWebPreviewFollowTheSwitches() {
        val state = sampleState()
        ImageComposeScene(360, 780) { LuminaTheme(false, state.styles) { ChatStylePage(state) } }.use { scene ->
            var time = 0L
            fun settle() = repeat(16) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun label(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == text } == true
            }
            fun click(text: String) {
                assertTrue(assertNotNull(label(text), text).config[SemanticsActions.OnClick].action!!())
                settle()
            }
            settle()
            assertNull(label("河畔车站"))
            click("AI 回复")
            assertNotNull(label("河畔车站"))
            click("显示气泡")
            assertFalse(state.styles.wrapReply)
            click("气泡包裹网页")
            assertTrue(state.styles.wrapReply)
            click("显示气泡")
            assertFalse(state.styles.wrapReply)
            click("显示气泡")
            assertTrue(state.styles.wrapReply)
            click("浅色")
            click("深色")
            click("气泡颜色")
            val swatch = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("#7355BC") == true
            }
            assertTrue(swatch.config[SemanticsActions.OnClick].action!!())
            settle()
            click("完成")
            assertEquals(0xff7355bc.toInt(), state.styles.dark[Paint.Reply])
            assertNull(state.styles.light[Paint.Reply])
            click("文字排版")
            assertNull(label("河畔车站"))
            click("排版跟随")
            click("AI 跟随我的消息")
            assertEquals(Follow.Assistant, state.styles.follow)
            assertNull(label("正文排版"))
            click("排版跟随")
            click("各自设置")
            assertNotNull(label("正文排版"))
            click("消息间距")
            assertNotNull(label("一起去看晚霞吧。"))
        }
    }
}
