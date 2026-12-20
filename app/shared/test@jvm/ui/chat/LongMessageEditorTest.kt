package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.HistoryStart
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageComposer
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageEditor
import io.github.kineks0_0.luminaweave.ui.chat.components.draftOverflows
import io.github.kineks0_0.luminaweave.ui.theme.ComposerTextStyle
import kotlin.test.*

class LongMessageEditorTest {
    @Test
    fun predictionStartingOnSixthLineDoesNotExpandDraft() {
        ImageComposeScene(360, 720) {
            val measure = rememberTextMeasurer()
            val style = ComposerTextStyle
            val width = measure.measure("海边", style).size.width
            val five = "一\n二\n三\n四\n海边"
            val layout = measure.measure(five + "吧", style, constraints = Constraints(maxWidth = width))
            assertEquals(6, layout.lineCount)
            assertFalse(layout.draftOverflows(five, measure))
            assertTrue(layout.draftOverflows(five + "吧", measure))
        }.use { it.render(0L).close() }
    }

    @Test
    fun draftExpandsOnlyAfterFiveLinesAndSharesTextWithComposer() {
        val chat = sampleState().current
        var sends = 0
        val five = "一\n二\n三\n四\n五"
        chat.draft = five
        ImageComposeScene(360, 720) {
            MessageComposer(chat, true, false, rememberCoroutineScope(), null) { sends++ }
        }.useEditor {
            settle()
            assertNull(control("展开编辑"))
            chat.draft = "$five\n六"
            settle()
            assertNotNull(control("消息输入框"))[SemanticsActions.SetSelection].action!!(1, 3, false)
            settle()
            expand()
            val body = assertNotNull(control("消息正文"))
            assertEquals(chat.draft, body[SemanticsProperties.EditableText].text)
            assertEquals(TextRange(1, 3), body[SemanticsProperties.TextSelectionRange])
            val edited = "长文本".repeat(60)
            body[SemanticsActions.SetText].action!!(AnnotatedString(edited))
            settle()
            click("收起")
            assertEquals(edited, chat.draft)
            assertEquals(0, sends)
            expand()
            click("发送")
            assertEquals(1, sends)
            assertNull(control("消息正文"))
            chat.draft = five
            settle()
            assertNull(control("展开编辑"))
        }
    }

    @Test
    fun expandedDraftShowsBranchAndBudgetNotices() {
        val state = sampleState()
        state.start(Role.Lan)
        val chat = state.current
        chat.select(chat.active, HistoryStart)
        chat.draft = "草稿".repeat(100)
        val warning = "未发送，本轮输入已超出可用预算"
        chat.notice = warning
        ImageComposeScene(360, 720) { ChatScreen(state, {}, {}) }.useEditor {
            fun count(label: String) = nodes().count {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }
            settle()
            expand()
            assertEquals(2, count("发送将新建分支"))
            assertEquals(2, count(warning))
            assertEquals(1, count("回到原处"))
            chat.notice = null
            settle()
            assertEquals(0, count(warning))
            click("收起")
            assertEquals(1, count("发送将新建分支"))
        }
    }

    @Test
    fun existingMessageConfirmsOnlyWhenTextChanged() {
        val chat = sampleState().chats.first { it.messages.isNotEmpty() }
        val message = chat.messages.first()
        var closed = false
        ImageComposeScene(360, 720) {
            MessageEditor(chat, message, false) { closed = true }
        }.useEditor {
            fun body() = assertNotNull(control("消息正文"))
            settle()
            body()[SemanticsActions.SetText].action!!(AnnotatedString("正在修改"))
            settle()
            click("取消")
            assertFalse(closed)
            click("继续编辑")
            assertEquals("正在修改", body()[SemanticsProperties.EditableText].text)
            body()[SemanticsActions.SetText].action!!(AnnotatedString(message.text))
            settle()
            click("取消")
            assertTrue(closed)
        }
    }

    private fun ImageComposeScene.useEditor(block: EditorScene.() -> Unit) = use { EditorScene(it).block() }

    private class EditorScene(val scene: ImageComposeScene) {
        var frame = 0L
        fun settle() = repeat(30) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun control(label: String) = nodes().singleOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
        }?.config
        fun expand() {
            assertNotNull(control("展开编辑"))[SemanticsActions.OnClick].action!!()
            settle()
        }
        fun click(label: String) {
            nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }.config[SemanticsActions.OnClick].action!!()
            settle()
        }
    }
}
