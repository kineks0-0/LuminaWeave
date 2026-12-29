package io.github.kineks0_0.luminaweave.ui.settings.storage

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.openTransfer
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.ui.sessions.ExportChatDialog
import java.io.ByteArrayOutputStream
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import kotlin.test.*

class DataTransferPageTest {
    @Test
    fun singleChatOnlySelectsTheChatAndRoleAndRequiresExplicitOverwrite() = withDatabase { path ->
        reopen(path) { app ->
            val chat = app.chats.single { it.title == "东岸来信" }
            app.openTransfer(chat = chat)
            val request = assertNotNull(app.pendingBackup)
            assertEquals(setOf(BackupGroup.Chats, BackupGroup.Characters), request.fixed.keys)
            assertEquals(setOf(chat.id.toString()), request.fixed.getValue(BackupGroup.Chats).keys)
            assertEquals(setOf(chat.role.id), request.fixed.getValue(BackupGroup.Characters).keys)
            assertTrue(request.initial.isEmpty())
            assertTrue(request.options.keys.all { it in setOf(BackupGroup.Books, BackupGroup.Personas, BackupGroup.Presets) })
            val output = ByteArrayOutputStream()
            assertTrue(app.exportData(request.fixed, output, singleChat = true))
            val backup = DataBackup { output.toByteArray().inputStream() }
            app.openTransfer(backup, singleChat = true)
            val restore = assertNotNull(app.pendingBackup)
            assertEquals(setOf(BackupGroup.Chats), restore.fixed.keys)
            assertTrue(restore.initial.isEmpty())
            ImageComposeScene(360, 720) { DataTransferPage(app) }.use { scene ->
                var time = 0L
                fun settle() = repeat(24) { scene.render(time++ * 16_666_667L).close() }
                fun label(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                    .singleOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true }
                fun click(text: String) {
                    assertTrue(assertNotNull(label(text)).config[SemanticsActions.OnClick].action!!())
                    settle()
                }
                settle()
                assertNull(label("全选"))
                val role = "覆盖本地「阿岚」"
                assertEquals(ToggleableState.Off, assertNotNull(label(role)).config[SemanticsProperties.ToggleableState])
                click(role)
                click("确认导入")
                assertNotNull(label("角色卡与头像「阿岚」"))
                assertNotNull(label("其他使用这些资料的会话也会受到影响。"))
                click("返回选择")
                assertEquals(ToggleableState.On, assertNotNull(label(role)).config[SemanticsProperties.ToggleableState])
                assertEquals(1, app.chats.count { it.title == chat.title })
            }
        }
    }

    @Test
    fun textExportOnlyOffersHiddenMessagesForTheActiveBranch() {
        val app = sampleState()
        val chat = app.chats.single { it.title == "东岸来信" }
        val other = chat.branches.first { it != chat.active }
        other.messages[other.messages.lastIndex] = other.messages.last().copy(extensions = hiddenExtension(0))
        app.exportingChat = chat
        ImageComposeScene(360, 720) { ExportChatDialog(app) }.use { scene ->
            var time = 0L
            fun settle() = repeat(30) { scene.render(time++ * 16_666_667L).close() }
            fun label(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .singleOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true }
            fun click(text: String) {
                assertTrue(assertNotNull(label(text)).config[SemanticsActions.OnClick].action!!())
                settle()
            }
            settle()
            click("格式")
            click("TXT · 当前分支")
            assertNull(label("包含隐藏消息"))
            chat.select(other)
            settle()
            val row = assertNotNull(label("包含隐藏消息"))
            assertEquals(ToggleableState.Off, row.config[SemanticsProperties.ToggleableState])
            click("包含隐藏消息")
            assertEquals(ToggleableState.On, assertNotNull(label("包含隐藏消息")).config[SemanticsProperties.ToggleableState])
            click("格式")
            click("单会话存档 ZIP")
            click("下一步")
            assertNull(app.exportingChat)
            assertTrue(assertNotNull(app.pendingBackup).singleChat)
        }
    }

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
                assertTrue(node.config[SemanticsActions.OnClick].action!!())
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
