package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.ui.settings.SendPreviewPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SendAnimationTest {
    @Test fun selectionSurvivesRestart() = withEmptyDatabase { path ->
        reopen(path) {
            assertEquals(SendAnimation.Fly, it.sendAnimation)
            it.changeSendAnimation(SendAnimation.Rise)
        }
        reopen(path) { assertEquals(SendAnimation.Rise, it.sendAnimation) }
    }

    @Test fun flyFromExpandedEditor() {
        val state = AppState(false)
        state.configureModel()
        state.changeSendAnimation(SendAnimation.Fly)
        val chat = state.current
        val draft = (1..12).joinToString("\n") { "第 $it 行，今晚要去哪里？" }
        chat.draft = draft
        ImageComposeScene(360, 640) { ChatScreen(state, {}, {}) }.use { scene ->
            var time = 0L
            fun frame() {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            repeat(4) { frame() }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("展开编辑") == true
            }.config[SemanticsActions.OnClick].action!!()
            repeat(26) { frame() }
            nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "发送"
            }.config[SemanticsActions.OnClick].action!!()
            repeat(26) { frame() }
            assertEquals("", chat.draft)
            assertEquals(draft, chat.messages.single { it.fromUser }.text)
            chat.stop()
        }
    }

    @Test fun previewReplaysWithoutSending() = runBlocking {
        val state = sampleState()
        val chat = state.current
        chat.draft = "保留草稿"
        val messages = chat.messages.toList()
        ImageComposeScene(360, 700) { SendPreviewPage(state) {} }.use { scene ->
            var frame = 0L
            fun render() {
                Snapshot.sendApplyNotifications()
                scene.render(frame++ * 16_666_667L).close()
            }
            fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            fun click(label: String) {
                nodes().first { node -> SemanticsActions.OnClick in node.config &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }.config[SemanticsActions.OnClick].action!!()
                repeat(3) { render() }
            }
            fun sent() = nodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "说点什么…" }
            }
            repeat(3) { render() }
            click("0.33×")
            for (style in SendAnimation.entries) {
                click(style.label)
                assertEquals(style, state.sendAnimation)
                assertFalse(sent())
                delay(450)
                repeat(65) { render() }
                assertTrue(sent())
                click("重播")
                assertFalse(sent())
            }
            assertEquals(messages, chat.messages.toList())
            assertEquals("保留草稿", chat.draft)
        }
    }
}
