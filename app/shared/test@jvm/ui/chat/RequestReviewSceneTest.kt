package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.llm.RequestTrace
import io.github.kineks0_0.luminaweave.ui.chat.components.request.RequestContent
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPanel
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlinx.coroutines.*
import kotlin.test.*

class RequestReviewSceneTest {
    private var frame = 0L
    private fun ImageComposeScene.settle(frames: Int = 36) = repeat(frames) {
        Snapshot.sendApplyNotifications()
        render(frame++ * 16_666_667L).close()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun ImageComposeScene.find(label: String) = nodes().lastOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.any { s -> s.text.startsWith(label) } == true ||
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun ImageComposeScene.click(label: String, frames: Int = 36) {
        assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!.invoke())
        settle(frames)
    }
    private fun ImageComposeScene.search(label: String, query: String) {
        click(label)
        assertTrue(nodes().single { SemanticsActions.SetText in it.config }
            .config[SemanticsActions.SetText].action!!(AnnotatedString(query)))
        settle()
    }

    @Test fun previewAnimatesFullscreenAndReturnsToTheDraggedHeight() = runBlocking {
        val state = AppState(false)
        state.current.draft = "渡口"
        ImageComposeScene(320, 640) {
            LuminaTheme(true) { ChatPanel(state, Panel.Preview) {} }
        }.use { scene ->
            withTimeout(5000) {
                do { scene.settle(); delay(5) } while (scene.find("发送顺序") == null)
            }
            fun titleTop() = assertNotNull(scene.find("提示词预览")).boundsInWindow.top
            fun touch(type: PointerEventType, y: Float) {
                scene.sendPointerEvent(type, Offset(160f, y), timeMillis = frame * 17, type = PointerType.Touch)
                scene.render(frame++ * 16_666_667L).close()
            }
            val before = titleTop()
            touch(PointerEventType.Press, 530f)
            touch(PointerEventType.Move, 490f)
            touch(PointerEventType.Move, 390f)
            touch(PointerEventType.Release, 390f)
            scene.settle()
            val dragged = titleTop()
            assertTrue(dragged < before)
            scene.click("展开全屏", frames = 6)
            val expanding = titleTop()
            scene.settle()
            val full = titleTop()
            assertTrue(full < expanding && expanding < dragged)
            scene.click("收起全屏", frames = 6)
            val shrinking = titleTop()
            assertTrue(full < shrinking && shrinking < dragged)
            scene.settle()
            assertEquals(dragged, titleTop())
        }
    }

    @Test fun searchOpensHistoryAndMovesBetweenDistantMatches() = runBlocking<Unit> {
        val state = AppState(false)
        val messages = state.current.active.messages
        messages.clear()
        for (id in 1..12) {
            val text = if (id == 11) "起雾了。".repeat(220) + "水声。" else if (id == 12) "第二次水声。" else "灯塔"
            messages.add(ChatMessage(id, id - 1, id % 2 == 0, text))
        }
        ImageComposeScene(320, 700) {
            LuminaTheme(true) { ChatPanel(state, Panel.Preview) {} }
        }.use { scene ->
            withTimeout(5000) {
                do { scene.settle(); delay(5) } while (scene.find("发送顺序") == null)
            }
            assertNull(scene.find("消息 11"))
            scene.search("搜索来源和正文", "水声")
            assertNotNull(scene.find("1/2"))
            assertNotNull(scene.find("消息 11"))
            scene.click("下一个匹配")
            assertNotNull(scene.find("2/2"))
            assertNotNull(scene.find("消息 12"))
            scene.click("展开全屏")
            assertNotNull(scene.find("2/2"))
            scene.click("收起全屏")
            assertNotNull(scene.find("消息 12"))
            scene.click("上一个匹配")
            assertNotNull(scene.find("1/2"))
        }
    }

    @Test fun searchRevealsNestedJsonAndKeepsResponsesSeparate() {
        val request = """{"messages":[{"role":"system","content":"渡口在西岸。\n末班船会在子时前靠岸。"}]}"""
        val raw = "data: {\"delta\":\"子时。\"}\n\ndata: [DONE]\n\nevent: error\ndata: interrupted"
        val judge = RequestTrace("{}", "判断请求", "判断响应")
        val trace = RequestTrace("{}", request, raw, "部分正文", uiDecision = judge)
        ImageComposeScene(320, 700) {
            LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) {
                Surface { Column { RequestContent(trace.overview, trace, false, fullPage = true) } }
            }
        }.use { scene ->
            scene.settle()
            assertNotNull(scene.find("部分正文"))
            scene.click("原始请求")
            assertNull(scene.find("展开正文"))
            scene.search("搜索当前内容", "西岸")
            assertNotNull(scene.find("1/1"))
            scene.click("展开正文")
            assertNotNull(scene.find("渡口在西岸。\n末班船"))
            scene.click("原始响应")
            assertNotNull(scene.find("data: [DONE]"))
            scene.click("OpenUI 判断")
            assertNotNull(scene.find("判断响应"))
            scene.click("主请求")
            assertNotNull(scene.find("部分正文"))
        }
    }
}
