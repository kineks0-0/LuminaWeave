package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatOptionsPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPluginsPanel
import io.github.kineks0_0.luminaweave.ui.chat.panels.cardLimitations
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*

class CardDiagnosticsTest {
    @Test
    fun plainCardHasNoMissingScriptWarningAndRestrictionsStayUnchanged() = runBlocking {
        val state = sampleState()
        state.plugins.loadFrontend()
        assertTrue(state.cardLimitations(true).isEmpty())
        state.plugins.enableTavernHelper(false)
        val chat = state.current
        chat.draft = "上船吗"
        val messages = chat.messages.toList()
        assertTrue(state.cardLimitations(true).single().contains("限制酒馆网页访问对话"))
        assertFalse(state.plugins.tavernHelper)
        assertEquals("上船吗", chat.draft)
        assertEquals(messages, chat.messages)
        state.plugins.enableTavernHelper(true)
        assertTrue(state.cardLimitations(true).isEmpty())
        state.plugins.enableTavern(false)
        assertTrue(state.cardLimitations(true).single().contains("酒馆兼容已关闭"))
    }

    @Test
    fun reportsOnlyTheAffectedScriptAndUsesCurrentOverrides() = withDatabase { path ->
        val role = readCharacterCard("""{"name":"灯塔","description":"港口","first_mes":"登船",
            "extensions":{"tavern_helper":{"scripts":[
                {"enabled":true,"id":"plain","name":"计数","content":"void 0"},
                {"id":"web","name":"面板","enabled":false,"content":"document.title = '灯塔'"}
            ]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(role.copy(allowCardScripts = true), true))
                val web = state.webPreferences
                state.changeWebPreferences(web.copy(dependencies = web.dependencies - WebDependency.Helper))
                val checks = state.cardLimitations(true)
                assertTrue(checks.any { "酒馆助手注入" in it })
                assertTrue(checks.any { "已停用脚本「面板」" in it })
                assertTrue(checks.none { "计数" in it || "无法运行" in it })
                state.plugins.setScriptEnabled(state.current, role.role.tavernScripts.last(), true)
                assertTrue(state.cardLimitations(true).any { "需要网页环境" in it })
                state.changeWebPreferences(web)
                assertTrue(state.cardLimitations(true).isEmpty())
                assertTrue(state.cardLimitations(false).any { "当前平台" in it })
            }
        }
    }

    @Test
    fun scriptLoadErrorBelongsOnlyToTheAffectedSession() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"旅店","description":"港口","first_mes":"入住",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"bad","name":"登记","content":"throw Error('房号缺失')"}]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.tavern.refresh()
                assertTrue(state.cardLimitations(true).any { "登记" in it && "房号缺失" in it })
                state.plugins.setScriptEnabled(state.current, card.role.tavernScripts.single(), false)
                assertTrue(state.cardLimitations(true).none { "房号缺失" in it })
                val session = assertNotNull(state.tavern.session)
                session.reportScriptError("Uncaught SyntaxError: invalid token", "消息 1")
                session.reportScriptError("Uncaught ReferenceError: missing", "消息 2")
                assertTrue(state.cardLimitations(true).any { "消息 1" in it && "网页脚本解析失败" in it })
                assertTrue(state.cardLimitations(true).any { "消息 2" in it && "网页脚本运行出错" in it })
                session.webErrors.remove("消息 2")
                assertTrue(state.cardLimitations(true).any { "消息 1" in it })
                assertTrue(state.cardLimitations(true).none { "消息 2" in it })
                state.start(state.chats.last().role)
                assertTrue(state.cardLimitations(true).none { "登记" in it || "网页脚本解析失败" in it })
            }
        }
    }

    @Test
    fun buttonCallbackFailureIsReportedWithoutTreatingConsoleLogsAsFailures() = withDatabase { path ->
        val script = """
            console.error('普通日志')
            replaceScriptButtons([{name:'取票'}])
            eventOnButton('取票', async () => { throw Error('缺少凭证') })
        """
        val card = readCharacterCard("""{"name":"导游","description":"港口","first_mes":"开始",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"port","name":"船票","content":${JsonPrimitive(script)}}]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.panel = null
                state.tavern.refresh()
                val session = assertNotNull(state.tavern.session)
                assertTrue(state.cardLimitations(true).isEmpty())
                state.tavern.click(session, "port", "取票")
                val error = state.cardLimitations(true).single()
                assertContains(error, "船票")
                assertContains(error, "缺少凭证")
                assertNull(session.runtimeError)
                state.plugins.setScriptEnabled(state.current, card.role.tavernScripts.single(), false)
                assertTrue(state.cardLimitations(true).none { "缺少凭证" in it })
            }
        }
    }

    @Test
    fun diagnosticsIsAccessibleWithTavernOff() {
        val state = sampleState()
        state.plugins.enableTavern(false)
        ImageComposeScene(360, 780) {
            LuminaTheme(dark = false) {
                Column {
                    if (state.panel == Panel.Plugins) ChatPluginsPanel(state) { state.panel = Panel.Options }
                    else ChatOptionsPanel(state) { state.panel = it }
                }
            }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(30) { scene.render(time++ * 16_666_667L).close() }
            fun find(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { value -> text in value.text } == true }
            settle()
            assertNull(find("角色卡诊断"))
            assertTrue(assertNotNull(find("会话插件")).config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertTrue(assertNotNull(find("角色卡诊断")).config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertNotNull(find("酒馆兼容已关闭"))
            assertTrue(assertNotNull(find("酒馆兼容设置")).config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertNotNull(find("启用酒馆兼容"))
            assertFalse(state.plugins.tavernEnabled)
        }
    }
}
