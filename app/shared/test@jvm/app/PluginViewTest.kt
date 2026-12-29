package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.*
import io.github.kineks0_0.luminaweave.data.local.plugin.readBuiltInPlugins
import io.github.kineks0_0.luminaweave.domain.plugin.*
import java.io.File
import io.github.kineks0_0.luminaweave.plugins.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlin.test.*

class PluginViewTest {
    private val bundled = runBlocking { readBuiltInPlugins() }
    private val shelf = bundled.single { it.id == "luminaweave.role-shelf" }
    private val novel = bundled.single { it.id == "luminaweave.visual-novel" }
    private val roles = mapOf("current" to "阿岚")
    private val options = """{"choices":["走上前接过信","询问寄信日期"]}"""

    @Test
    fun developerLogCapturesConsoleAndErrorsOnlyWhileEnabled() = runBlocking {
        val plugin = shelf.copy(script = """host.onActivate(() => {console.warn("试运行"); throw Error("脚本失败")})""")
        PluginLog.enable(true)
        try {
            assertFails { plugin.activate() }
            val entries = PluginLog.entries.value
            assertTrue(entries.any { it.level == "WARN" && it.text == "试运行" && shelf.name in it.source })
            assertTrue(entries.any { it.level == "ERROR" && "脚本失败" in it.text })
        } finally {
            PluginLog.enable(false)
        }
        assertFails { plugin.activate() }
        assertTrue(PluginLog.entries.value.isEmpty())
    }

    @Test
    fun nativeReadersUseTheOriginalSlotsAndChoicePayload() {
        assertSame(Galgame, novel.native)
        assertSame(RoleShelf, shelf.native)
        assertEquals(setOf(ViewSlot.Reply, ViewSlot.Chat), novel.views.keys)
        assertEquals(setOf(ViewSlot.Home), shelf.views.keys)
        assertTrue(novel.script.isEmpty() && shelf.script.isEmpty())
        assertEquals(listOf("走上前接过信", "询问寄信日期"), Galgame.choices(Json.parseToJsonElement(options).jsonObject))
        assertTrue(Galgame.choices(buildJsonObject { put("choices", 1) }).isEmpty())
    }

    @Test
    fun novelAcceptsTwoOrMoreDistinctActions() {
        val field = Galgame.fields().single()
        fun payload(vararg actions: String) = buildJsonObject {
            put("choices", JsonArray(actions.map(::JsonPrimitive)))
        }
        assertNull(Galgame.receive(field, payload("等待")))
        assertNull(Galgame.receive(field, payload("等待", " 等待 ", "")))
        val actions = List(12) { "行动${it + 1}" }
        val data = payload(*actions.toTypedArray())
        assertEquals(actions, Galgame.choices(assertNotNull(Galgame.receive(field, data))))
    }

    @Test
    fun rejectsUnknownSlotsActionsAndLinks() {
        assertFails { PluginPackage(novel.manifest.replace("\"chat\"", "\"home\""), novel.script) }
        assertFails { parseLayout("""{"body":{"type":"button","text":"点击","action":0}}""", ViewSlot.Reply, roles.keys) }
        val open = """{"body":{"type":"text","text":"阅读"},"actions":[{"type":"openRole","role":"current"}]}"""
        assertFails { parseLayout(open, ViewSlot.Chat, roles.keys) }
        assertFails { parseLayout(open, ViewSlot.Home, emptySet()) }
        assertEquals(1, parseViewAction("lumina://action/1"))
        for (link in listOf("https://action/1", "lumina://action/-1", "lumina://action/0?text=other")) {
            assertNull(parseViewAction(link))
        }
    }

    @Test
    fun onlyLongTermMemoryStartsEnabledAndBuiltInsCannotBeReplacedOrUninstalled() = withDatabase { path ->
        reopen(path) { state ->
            val plugins = state.plugins
            assertFalse(state.developerMode)
            assertEquals(bundled, plugins.installed.toList())
            assertTrue(plugins.installed.all { it.builtIn })
            val memory = plugins.installed.single { it.enabled }
            assertEquals(memory, plugins.chatPlugins.single())
            assertSame(LongTermMemory, plugins.native.provider(state.current))
            assertFailsWith<IllegalArgumentException> { plugins.uninstall(shelf) }
            assertFailsWith<IllegalArgumentException> { plugins.install(novel) }
            assertEquals(bundled, plugins.installed.toList())
            plugins.enable(memory, false)
        }
        reopen(path) { state ->
            assertNull(state.plugins.native.provider(state.current))
            assertTrue(state.plugins.chatPlugins.isEmpty())
        }
    }

    @Test
    fun draftAndSelectionsStayWithTheirConversationAndSurviveRestart() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                val plugins = state.plugins
                val books = plugins.enableBuiltIn("role-shelf")
                val story = plugins.enableBuiltIn("visual-novel")
                assertNull(plugins.selected())
                assertFalse(plugins.active(story, state.current))
                assertNull(plugins.runtime(story))
                assertNull(plugins.runtime(books))
                val chat = state.chats[2]
                val other = state.chats[1]
                state.open(chat)
                plugins.select(null, SelectedView(books, ViewSlot.Home))
                plugins.setOverride(story, chat, true)
                assertNull(plugins.selected(chat))
                val view = SelectedView(story, ViewSlot.Chat)
                plugins.select(chat, view)
                assertNull(plugins.selected(other))
                val reply = chat.messages.last()
                val branch = chat.active.id
                val option = ViewAction.FillDraft(Galgame.choices(Json.parseToJsonElement(options).jsonObject).first())
                fun click() = state.applyViewAction(chat, branch, reply, view, option)
                chat.draft = "手写草稿"
                click()
                assertEquals("手写草稿", chat.draft)
                chat.draft = ""
                state.applyViewAction(chat, branch + 1, reply, view, option)
                assertEquals("", chat.draft)
                state.open(other)
                click()
                assertEquals("", other.draft)
                assertEquals("", chat.draft)
                state.open(chat)
                click()
                assertEquals("走上前接过信", chat.draft)
                chat.select(chat.branches[1])
                assertEquals("", chat.draft)
                click()
                assertEquals("", chat.draft)
                chat.select(chat.branches[0])
                assertEquals("走上前接过信", chat.draft)
                assertEquals(reply, chat.messages.last())
                assertNull(chat.lastRequest)
                state.changeDeveloperMode(true)
                state.changeDeveloperMode(false)
                assertEquals(books, plugins.selected()?.plugin)
                assertEquals(view, plugins.selected(chat))
            }
            reopen(path) { state ->
                val plugins = state.plugins
                val chat = state.current
                state.open(chat)
                assertEquals("走上前接过信", chat.draft)
                assertEquals(ViewSlot.Home, plugins.selected()?.slot)
                val view = assertNotNull(plugins.selected(chat))
                assertEquals(ViewSlot.Chat, view.slot)
                val reply = chat.messages.last()
                chat.draft = ""
                fun click(source: SelectedView) =
                    state.applyViewAction(chat, chat.active.id, reply, source, ViewAction.FillDraft("过期选项"))
                plugins.enable(view.plugin, false)
                click(view)
                assertNull(plugins.selected(chat))
                assertEquals("", chat.draft)
                plugins.enableBuiltIn("visual-novel")
                val current = plugins.selected(chat)!!
                click(view)
                assertEquals("", chat.draft)
                assertTrue(chat.editMessage(reply, "新对白"))
                click(current)
                assertEquals("", chat.draft)
                plugins.enable(plugins.selected()!!.plugin, false)
                assertNull(plugins.selected())
                assertNotNull(plugins.selected(chat))
                plugins.enable(current.plugin, false)
                assertNull(plugins.selected(chat))
            }
            reopen(path) { state ->
                val plugins = state.plugins
                assertSame(LongTermMemory, plugins.installed.single { it.enabled }.native)
                assertNull(plugins.selected())
                assertNull(plugins.selected(state.current))
                plugins.enableBuiltIn("role-shelf")
                plugins.enableBuiltIn("visual-novel")
                assertEquals(ViewSlot.Home, plugins.selected()?.slot)
                assertEquals(ViewSlot.Chat, plugins.selected(state.current)?.slot)
                assertNull(plugins.selected(state.chats[1]))
            }
        }
    }
}

internal fun sample(name: String): PluginPackage {
    val dir = generateSequence(File(".").absoluteFile) { it.parentFile }
        .map { it.resolve("samples/$name") }.first { it.isDirectory }
    return PluginPackage(dir.resolve("manifest.json").readText(), dir.resolve("main.js").readText())
}

internal suspend fun DeveloperPlugins.enableBuiltIn(name: String): PluginPackage {
    fun current() = installed.single { it.id == "luminaweave.$name" }
    enable(current(), true)
    return current()
}

internal suspend fun DeveloperPlugins.installAndEnable(sample: PluginPackage): PluginPackage {
    fun current() = installed.single { it.id == sample.id }
    install(sample)
    enable(current(), true)
    return current()
}
