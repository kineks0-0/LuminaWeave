package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import kotlin.test.*

class DataTransferPageTest {
    @Test
    fun rowExpandsAndCheckboxChangesOnlyItsGroup() {
        val app = sampleState()
        val service = ChatService("test", "测试", "https://example.com/v1", "secret")
        val model = ChatModel("model", service.id, "chat", 8192, 1024)
        app.configureModel(model.item("模型"), service, model)
        ImageComposeScene(360, 780) { DataTransferPage(app) }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun label(text: String) = nodes().singleOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
            }
            fun checkbox() = nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("角色卡与头像") == true
            }
            fun click(node: SemanticsNode) {
                node.config[SemanticsActions.OnClick].action!!()
                settle()
            }
            settle()
            assertEquals(ToggleableState.Off, label("包含 API 密钥")!!.config[SemanticsProperties.ToggleableState])
            click(label("包含 API 密钥")!!)
            click(label("导出")!!)
            assertNotNull(label("确认导出 API 密钥？"))
            click(label("取消")!!)
            assertNull(label("阿岚"))
            click(label("角色卡与头像")!!)
            assertEquals(ToggleableState.On, checkbox().config[SemanticsProperties.ToggleableState])
            click(label("阿岚")!!)
            assertEquals(ToggleableState.Indeterminate, checkbox().config[SemanticsProperties.ToggleableState])
            click(label("角色卡与头像")!!)
            assertNull(label("阿岚"))
            click(checkbox())
            assertEquals(ToggleableState.On, checkbox().config[SemanticsProperties.ToggleableState])
            click(checkbox())
            assertEquals(ToggleableState.Off, checkbox().config[SemanticsProperties.ToggleableState])
            assertTrue(nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "7/7" } == true })
            click(label("全选")!!)
            click(label("取消全选")!!)
            assertTrue(label("导出")!!.config.contains(SemanticsProperties.Disabled))
            assertNull(label("包含 API 密钥"))
            click(label("全选")!!)
            assertEquals(ToggleableState.Off, label("包含 API 密钥")!!.config[SemanticsProperties.ToggleableState])
        }
    }
}
