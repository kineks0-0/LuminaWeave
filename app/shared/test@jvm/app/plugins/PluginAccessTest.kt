package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.app.installAndEnable
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.chat.MessageEdited
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.coroutines.*
import kotlin.test.*

class PluginAccessTest {
    private val timeline = PluginPackage(
        """{"id":"timeline","name":"时间线","entry":"main.js","sdk":1,"version":"1",
            "sessionEvents":["activate","open","manual"],
            "declarations":[{"name":"message.edited","purpose":"监听"},{"name":"message.read","purpose":"正文"},
                {"name":"extension.write","purpose":"标题"},{"name":"network","purpose":"未开放"}]}""",
        """
            host.onSession(s => {
                if (s.isAssistant || s.reason !== "manual") return
                for (const e of s.pendingEdits()) s.requestUpdate(e.messageId)
                s.requestUpdate(9999)
            })
            host.onMessageEdited(async e => {
                if (e.isAssistant) return false
                const text = await e.readText()
                await e.saveExtension({title: e.reason + " · " + text})
            })
        """.trimIndent()
    )

    private fun withPluginDatabase(test: suspend (String) -> Unit) = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) { test(path) }
    }

    private suspend fun until(done: () -> Boolean) = withTimeout(5000) { while (!done()) delay(10) }

    private fun PluginPackage.without(ability: String) =
        copy(manifest = manifest.replace(ability, "unsupported"))

    @Test
    fun accessIsCheckedByHostEvenWhenTheScriptAttemptsToBypassTheSdk() = runBlocking {
        val event = MessageEdited(1, 2, 1, false)
        val p = timeline.copy(enabled = true)
        assertFalse(p.allows("network"))
        assertNull(p.without(EditEvents).timelineTitle(event, "正文", false))
        assertFails { p.without(ReadMessage).timelineTitle(event, "正文", false) }
        val direct = p.without(ReadMessage).copy(script = """host.onMessageEdited(e => e.saveExtension({title: typeof readCurrentText}))""")
        assertEquals("undefined", direct.timelineTitle(event, "正文", false))
        assertFails { p.without(WriteExtension).timelineTitle(event, "正文", false) }
        assertNull(p.timelineTitle(event, "助手消息", true))
        assertEquals("edit · 正文", p.timelineTitle(event, "正文", false))
    }

    @Test
    fun defaultsOverridesAndUninstallSurviveRestart() = withPluginDatabase { path ->
        reopen(path) { state ->
            val plugins = state.plugins
            val installed = plugins.installAndEnable(timeline)
            val chat = state.chats[2]
            val other = state.chats[3]
            assertFalse(plugins.active(installed, chat))
            plugins.setOverride(installed, chat, true)
            plugins.setOverride(installed, other, false)
            plugins.setDefault(installed, true)
            val p = plugins.installed.single { !it.builtIn }
            assertTrue(plugins.active(p, chat))
            assertFalse(plugins.active(p, other))
            assertTrue(plugins.active(p, state.current))
        }
        reopen(path) { state ->
            val plugins = state.plugins
            val p = plugins.installed.single { !it.builtIn }
            val chat = state.chats[2]
            val other = state.chats[3]
            assertTrue(p.allows(ReadMessage))
            assertFalse(p.allows("network"))
            assertEquals(true, plugins.overrideFor(p, chat))
            assertEquals(false, plugins.overrideFor(p, other))
            assertTrue(plugins.active(p, chat))
            assertFalse(plugins.active(p, other))
            plugins.setOverride(p, other, null)
            assertTrue(plugins.active(p, other))
            plugins.enable(p, false)
            assertFalse(plugins.active(plugins.installed.single { !it.builtIn }, chat))
            plugins.uninstall(plugins.installed.single { !it.builtIn })
            plugins.install(timeline)
            val fresh = plugins.installed.single { !it.builtIn }
            assertFalse(fresh.enabled || fresh.defaultEnabled)
            assertTrue(fresh.allows(EditEvents))
            assertNull(plugins.overrideFor(fresh, chat))
        }
        reopen(path) { state ->
            val p = state.plugins.installed.single { !it.builtIn }
            assertNull(state.plugins.overrideFor(p, state.chats[2]))
            assertFalse(p.enabled)
        }
    }

    @Test
    fun onlyThePluginCanRequestUpdatesForMissingTitles() = withPluginDatabase { path ->
        reopen(path) { state ->
            val plugins = state.plugins
            val p = plugins.installAndEnable(timeline)
            val runtime = assertNotNull(plugins.runtime(p))
            val chat = state.chats.first { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            val other = state.chats.first { it.title == "花店的雨天" }
            assertTrue(state.loadHistory(other))
            val shared = chat.messages.first()
            assertTrue(chat.editMessage(shared, "旧剧情"))
            plugins.setOverride(p, chat, true)
            state.open(chat)
            assertTrue(other.editMessage(other.messages.first(), "另一会话"))
            assertTrue(chat.editMessage(chat.messages.last(), "新剧情"))
            until { chat.messages.last().extension(p.owner) == "edit · 新剧情" }
            assertNull(chat.messages.first().extension(p.owner))
            assertNull(other.messages.first().extension(p.owner))
            assertEquals(1, runtime.edits)
            runtime.session(chat.id, "manual")
            until { chat.messages.first().extension(p.owner) == "refresh · 旧剧情" }
            assertEquals(1, runtime.edits)
            assertTrue(chat.branches.all { it.messages.first().extension(p.owner) == "refresh · 旧剧情" })
            plugins.install(timeline.without(ReadMessage))
            assertTrue(chat.editMessage(chat.messages.first(), "更新后"))
            until { plugins.runtime(p)?.error(chat) != null }
            assertNull(chat.messages.first().extension(p.owner))
            plugins.enable(plugins.installed.single { !it.builtIn }, false)
            assertNull(plugins.runtime(p))
            assertNull(chat.lastRequest)
        }
    }

    @Test
    fun disablingSessionOrPluginWhileRunningDiscardsPendingOutput() = withPluginDatabase { path ->
        reopen(path) { state ->
            val plugins = state.plugins
            val delayed = timeline.copy(script = """
                host.onSession(() => {})
                host.onMessageEdited(async e => {
                    const text = await e.readText()
                    await e.saveExtension({ title: text })
                    if (text === "等待") await new Promise(() => {})
                })
            """.trimIndent())
            val p = plugins.installAndEnable(delayed)
            val chat = state.chats.first { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            plugins.setOverride(p, chat, true)
            val runtime = assertNotNull(plugins.runtime(p))
            assertTrue(chat.editMessage(chat.messages.first(), "等待"))
            until { runtime.edits == 1 }
            plugins.setOverride(p, chat, false)
            plugins.setOverride(p, chat, true)
            assertNull(chat.messages.first().extension(p.owner))
            assertTrue(chat.editMessage(chat.messages.first(), "继续"))
            until { chat.messages.first().extension(p.owner) == "继续" }
            assertTrue(chat.editMessage(chat.messages.first(), "等待"))
            until { runtime.edits == 3 }
            plugins.enable(p, false)
            assertTrue(chat.editMessage(chat.messages.first(), "已停用"))
            assertNull(plugins.runtime(p))
            assertNull(chat.messages.first().extension(p.owner))
        }
    }

    @Test
    fun applicationOnlyPluginHasNoConversationAccess() = withPluginDatabase { path ->
        reopen(path) { state ->
            val app = PluginPackage(
                """{"id":"app","name":"应用","sdk":1,"version":"1","entry":"main.js","scope":"application"}""",
                """host.onActivate(() => { if (host.hasPermission("message.read")) throw new Error("read") })"""
            )
            state.plugins.install(app)
            state.plugins.enable(app, true)
            val installed = state.plugins.installed.single { !it.builtIn }
            assertFalse(installed.supportsChats)
            assertFalse(state.plugins.active(installed, state.current))
            assertFails { state.plugins.setOverride(installed, state.current, true) }
        }
    }

    @Test
    fun updatesUseTheNewDeclarationsAndKeepSwitches() = withPluginDatabase { path ->
        reopen(path) { state ->
            val plugins = state.plugins
            val enabled = plugins.installAndEnable(timeline)
            plugins.setOverride(enabled, state.current, true)
            plugins.install(timeline.without(ReadMessage))
            val updated = plugins.installed.single { !it.builtIn }
            assertFalse(updated.allows(ReadMessage))
            assertTrue(plugins.active(updated, state.current))
            plugins.install(timeline)
            assertTrue(plugins.installed.single { !it.builtIn }.allows(ReadMessage))
        }
    }
}
