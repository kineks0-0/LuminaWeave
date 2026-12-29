package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.HistoryStart
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.MessageComposer
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.MessageEditor
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.PredictionLayout
import io.github.kineks0_0.luminaweave.ui.theme.ComposerTextStyle
import kotlin.test.*

class LongMessageEditorTest {
    @Test
    fun predictionExpandsAndScrollsWithoutEditingTheDraft() {
        val keyboardVisible = mutableStateOf(false)
        val draft = TextFieldState()
        val hint = mutableStateOf("一起去看海吧。".repeat(20))
        val heights = mutableListOf<Int>()
        ImageComposeScene(320, 400) {
            Box(Modifier.onSizeChanged { heights.add(it.height) }) {
                PredictionLayout(draft.text.toString(), hint.value, keyboardVisible.value, 0, 1) {
                    BasicTextField(draft, textStyle = ComposerTextStyle)
                }
            }
        }.useEditor {
            settle()
            fun input() = nodes().single { SemanticsActions.SetText in it.config }.config
            assertTrue(input()[SemanticsActions.RequestFocus].action!!())
            settle()
            val single = heights.last()
            assertTrue(single in 20..30)
            keyboardVisible.value = true
            settle()
            assertEquals(125, heights.last())
            assertTrue(heights.any { it in (single + 1) until 125 })
            assertNotNull(control("${hint.value} 空格补全"))
            val scroll = nodes().single {
                val range = it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                range != null && range.maxValue() > 0f
            }
            val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!(0f, range.maxValue()))
            settle()
            assertEquals(range.maxValue(), range.value())
            heights.clear()
            keyboardVisible.value = false
            settle()
            assertTrue(input()[SemanticsProperties.Focused])
            assertNull(control("${hint.value} 空格补全"))
            assertTrue(heights.any { it in (single + 1) until 125 })
            assertEquals(single, heights.last())
            assertTrue(heights.max() <= 125)
            draft.setTextAndPlaceCursorAtEnd("我想")
            keyboardVisible.value = true
            hint.value = "去海边"
            settle()
            assertNotNull(control("去海边 双击空格补全"))
            hint.value = "去海边".repeat(20)
            settle()
            keyboardVisible.value = false
            settle()
            assertNotNull(control(hint.value))
            assertEquals(single, heights.last())
            assertEquals("我想", input()[SemanticsProperties.EditableText].text)
            keyboardVisible.value = true
            settle()
            assertNotNull(control("${hint.value} 双击空格补全"))
        }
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
            assertTrue(assertNotNull(control("消息输入框"))[SemanticsActions.SetSelection].action!!(1, 3, false))
            settle()
            expand()
            val body = assertNotNull(control("消息正文"))
            assertEquals(chat.draft, body[SemanticsProperties.EditableText].text)
            assertEquals(TextRange(1, 3), body[SemanticsProperties.TextSelectionRange])
            val edited = "长文本".repeat(60)
            assertTrue(body[SemanticsActions.SetText].action!!(AnnotatedString(edited)))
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
    fun messageMenuEditsThreeLinesInlineAndFourInSheet() {
        for (lines in 3..4) {
            val chat = AppState(false).current
            val body = (1..lines).joinToString("\n") { "第 $it 行" }
            chat.active.messages.add(ChatMessage(1, 0, true, body))
            ImageComposeScene(360, 720) { Transcript(chat, {}, {}, {}, {}) }.useEditor {
                settle()
                assertTrue(nodes().single { SemanticsActions.OnLongClick in it.config }
                    .config[SemanticsActions.OnLongClick].action!!())
                settle()
                click("编辑")
                assertEquals(body, assertNotNull(control("消息正文"))[SemanticsProperties.EditableText].text)
                assertEquals(lines == 4, nodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "编辑消息" } == true
                })
            }
        }
    }

    @Test
    fun keyboardKeepsHistoricalEditorBetweenTheChatBars() {
        val chat = AppState(false).current
        for (id in 1..5) chat.active.messages.add(ChatMessage(id, id - 1, id % 2 == 1, "第 ${id} 条"))
        val height = mutableStateOf(720.dp)
        ImageComposeScene(360, 720) {
            Box(Modifier.height(height.value)) {
                Transcript(chat, {}, {}, {}, {}, bars = PaddingValues(top = 72.dp, bottom = 80.dp))
            }
        }.useEditor {
            settle()
            val second = nodes().filter { SemanticsActions.OnLongClick in it.config }.sortedBy { it.boundsInRoot.top }[1]
            assertTrue(second.config[SemanticsActions.OnLongClick].action!!())
            settle()
            click("编辑")
            height.value = 360.dp
            settle()
            val input = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("消息正文") }
            assertEquals("第 2 条", input.config[SemanticsProperties.EditableText].text)
            assertTrue(input.boundsInRoot.top >= 72f)
            val save = nodes().single { it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == "完成" } == true }
            assertTrue(save.boundsInRoot.bottom <= 280f)
            click("取消")
            assertNull(control("消息正文"))
        }
    }

    @Test
    fun summarizedMessageOffersOneChoiceForAllAffectedBranches() {
        for (update in listOf(false, true)) {
            val chat = sampleState().chats.single { it.title == "东岸来信" }
            val message = chat.messages.first()
            for (branch in chat.branches) branch.summaries.add(MemorySummary(1, 1, 1, null, "旧事"))
            var closed = false
            ImageComposeScene(360, 720) {
                MessageEditor(chat, message, inline = update) { closed = true }
            }.useEditor {
                settle()
                val body = assertNotNull(control("消息正文"))
                assertTrue(body[SemanticsActions.SetText].action!!(AnnotatedString("新约定")))
                settle()
                click("完成")
                assertFalse(closed)
                assertTrue(nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { "2 个分支的记忆" in it.text } == true })
                if (update) {
                    val outside = Offset(8f, 24f)
                    scene.sendPointerEvent(PointerEventType.Press, outside, type = PointerType.Touch)
                    scene.sendPointerEvent(PointerEventType.Release, outside, type = PointerType.Touch)
                    settle()
                    assertFalse(closed)
                    assertEquals(message, chat.messages.first())
                    assertEquals("新约定", assertNotNull(control("消息正文"))[SemanticsProperties.EditableText].text)
                    assertNotNull(chat.summary)
                    click("完成")
                }
                click(if (update) "保存并更新记忆" else "仅保存消息")
                assertTrue(closed)
                assertTrue(chat.branches.all { it.messages.first().text == "新约定" })
                assertTrue(chat.branches.all { it.summaries.single().stale == update })
            }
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
            assertTrue(body()[SemanticsActions.SetText].action!!(AnnotatedString("正在修改")))
            settle()
            click("取消")
            assertFalse(closed)
            click("继续编辑")
            assertEquals("正在修改", body()[SemanticsProperties.EditableText].text)
            assertTrue(body()[SemanticsActions.SetText].action!!(AnnotatedString(message.text)))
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
            assertTrue(assertNotNull(control("展开编辑"))[SemanticsActions.OnClick].action!!())
            settle()
        }
        fun click(label: String) {
            assertTrue(nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }.config[SemanticsActions.OnClick].action!!())
            settle()
        }
    }
}
