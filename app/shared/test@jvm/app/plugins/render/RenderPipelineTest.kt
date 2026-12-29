package io.github.kineks0_0.luminaweave.app.plugins.render

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.validateRenderNodes
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.sdk.*
import io.github.kineks0_0.luminaweave.ui.chat.components.message.MessageDisplay
import io.github.kineks0_0.luminaweave.ui.render.RenderCache
import kotlinx.coroutines.*
import kotlin.test.*

class RenderPipelineTest {
    private fun js(body: String = "return input + context.messageId", stage: String = "afterRegex", extra: String = "") =
        PluginPackage("""{"id":"fixture","name":"示例","entry":"main.js","version":"1","sdk":1,
            "declarations":[{"name":"message.read","purpose":"显示消息"}],
            "renderNodes":[{"id":"mark","stage":"$stage","cache":"persistent","priority":120$extra}]}""",
            """host.registerRenderNode({id:"mark",async render(input,context){ $body }})""")

    private fun native(vararg nodes: RenderNode) = object : NativePlugin {
        override val id = "fixture.native"
        override val name = "示例"
        override val renderNodes = nodes.toList()
    }.asPackage()

    private val message = ChatMessage(7, 0, false, "原文")

    @Test
    fun orderedStagesKeepOriginalAndIsolateFailures() = runBlocking {
        val first = RenderNode("prefix", RenderPoint.AfterRegex, 10) { text, _ -> "A$text" }
        val error = RenderNode("bad", RenderPoint.AfterRegex, 20) { _, _ -> error("失败") }
        val end = RenderNode("suffix", RenderPoint.AfterRegex, 130) { text, _ -> text + "B" }
        val pipeline = RenderPipeline(listOf(js(), native(end, error, first)))
        val cache = RenderCache()
        suspend fun run() = pipeline.render(RenderPoint.AfterRegex, message.text, 1, 1, message, cache)
        assertEquals("A原文7B", run())
        assertEquals("A原文7B", run())
        assertEquals(3, cache.nodes.hits)
        assertEquals("原文", message.text)
        assertEquals("原文", pipeline.render(RenderPoint.AfterParse, message.text, 1, 1, message, cache))
        val failed = RenderPipeline(listOf(js("throw Error('test')"), native(end)))
        assertEquals("原文B", failed.render(RenderPoint.AfterRegex, message.text, 1, 1, message, cache))
    }

    @Test
    fun nativeAndScriptNullResultsKeepAndCacheUpstreamText() = runBlocking {
        var calls = 0
        val pass = RenderNode("mark", RenderPoint.AfterRegex) { _, _ ->
            calls++
            null
        }
        val pipeline = RenderPipeline(listOf(native(pass), js("return null")))
        val cache = RenderCache()
        repeat(2) {
            assertEquals(message.text, pipeline.render(RenderPoint.AfterRegex, message.text, 1, 1, message, cache))
        }
        assertEquals(1, calls)
        assertEquals(2, cache.nodes.hits)
    }

    @Test
    fun onlyRegisteredDownstreamConsumersReceiveUpdates() = runBlocking<Unit> {
        val bundle = readTavernFrontend()
        bundle.validateRenderNodes()
        assertEquals("script-panel", bundle.browserNode?.id)
        val before = RenderNode("before", RenderPoint.AfterParse, 20, incremental = true) { _, _ -> "错误" }
        val after = RenderNode("after", RenderPoint.AfterParse, 150, incremental = true) { text, _ -> "$text!" }
        val once = RenderNode("once", RenderPoint.AfterParse, 180) { _, _ -> "错误" }
        val node = js("return input + context.pageIndex", "afterParse", ""","update":"incremental"""")
        val pipeline = RenderPipeline(listOf(native(before, after, once), node), bundle)
        assertTrue(pipeline.hasIncrementalConsumers)
        assertEquals("更新2!", pipeline.render(RenderPoint.AfterParse, "更新", 1, 1, message, RenderCache(), 2, true))
        assertFails { node.copy(script = "").validateRenderNodes() }
        assertFails { node.copy(script = "void 0").validateRenderNodes() }
        assertFails { node.copy(script = node.script + ";" + node.script).validateRenderNodes() }
        assertFails { node.copy(manifest = node.manifest.replace("message.read", "extension.write")) }
        assertFails { node.copy(manifest = node.manifest.replace("afterParse", "afterRegex")) }
    }

    @Test
    fun installedNodesFollowSessionSwitchAndIsolateGeneratedHtml() = runBlocking {
        val state = AppState(false)
        val chat = state.current
        val node = js("return '<div>' + input + '</div>'")
        state.plugins.install(node)
        state.plugins.enable(node, true)
        assertTrue(chat.renderers.isEmpty())
        val plugin = state.plugins.installed.single { it.id == node.id }
        state.plugins.setOverride(plugin, chat, true)
        val display = MessageDisplay(chat)
        val entry = display.entry(message, 0)
        val frontend = readTavernFrontend()
        val result = entry.prepare(message.text, frontend, "示例")
        assertEquals("<div>原文</div>", result.text)
        assertTrue(result.pages.single().isolated)
        assertNull(result.pages.single().helper)
        val prefix = js("return '前言' + input")
        state.plugins.install(prefix)
        val original = entry.prepare("<div>卡片</div>", frontend, "示例")
        assertEquals("前言<div>卡片</div>", original.text)
        assertFalse(original.pages.single().isolated)
        assertNotNull(original.pages.single().helper)
        state.plugins.setOverride(plugin, chat, false)
        assertEquals("原文", entry.prepare(message.text, frontend, "示例").text)
    }

    @Test
    fun persistentResultSurvivesReopenAndRespectsInputAndVersion() = withDatabase { path ->
        suspend fun run(state: AppState, plugin: PluginPackage, input: String, branch: Int = 1): String {
            val chat = state.current
            val row = chat.messages.last()
            return RenderPipeline(listOf(plugin)).render(RenderPoint.AfterRegex, input, chat.id, branch, row, state.renderCache)
        }
        reopen(path) { state ->
            state.open(state.chats.single { it.id == 3 })
            run(state, js(), "甲")
        }
        reopen(path) { state ->
            state.open(state.chats.single { it.id == 3 })
            val id = state.current.messages.last().id
            assertEquals("甲$id", run(state, js(), "甲"))
            assertEquals(1, state.renderCache.nodes.diskHits)
            assertEquals("乙$id", run(state, js(), "乙"))
            assertEquals("甲$id", run(state, js(), "甲", 2))
            assertEquals("新", run(state, js("return '新'"), "甲"))
            assertEquals(1, state.renderCache.nodes.diskHits)
        }
    }
}
