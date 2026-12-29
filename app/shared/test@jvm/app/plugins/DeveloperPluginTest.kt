package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.samples.ExperienceSamples
import io.github.kineks0_0.luminaweave.data.local.plugin.readPluginArchive
import io.github.kineks0_0.luminaweave.domain.plugin.*
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlinx.coroutines.*

class DeveloperPluginTest {
    private val script = """
        host.onMessageEdited(async event => {
            const text = await event.readText()
            if (text === "异常") throw new Error("无法生成标题")
            await event.saveExtension({ title: event.contentRevision + " · " + text })
        })
    """.trimIndent()

    private fun archive(js: String = script, sdk: Int = 1, version: String = "1", entry: String = "main.js",
        id: String = "example.timeline"): ByteArray {
        val output = ByteArrayOutputStream()
        val permissions = listOf(EditEvents, ReadMessage, WriteExtension).joinToString { name ->
            val purpose = PluginPermissions.getValue(name)
            """{"name":"$name","purpose":"$purpose"}"""
        }
        val manifest = """{"sdk":$sdk,"id":"$id","name":"时间线","version":"$version",
            "entry":"$entry","declarations":[$permissions]}"""
        ZipOutputStream(output).use { zip ->
            for ((name, text) in mapOf("main.js" to js, "manifest.json" to manifest)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.encodeToByteArray())
            }
        }
        return output.toByteArray()
    }

    @Test
    fun archiveRejectsMissingEntriesAndOversizedScript() {
        assertFails { readPluginArchive(byteArrayOf()) }
        assertFails { readPluginArchive(archive(entry = "missing.js")) }
        for (id in listOf("luminaweave.role-shelf", "luminaweave.visual-novel", "luminaweave.tavern")) {
            assertFails { readPluginArchive(archive(id = id)) }
        }
        assertFails { readPluginArchive(archive("x".repeat(2 * 1024 * 1024 + 1))) }
    }

    @Test
    fun incompatibleOrBrokenUpdatesKeepTheEnabledPackageAcrossRestarts() = withDatabase { path ->
        val first = readPluginArchive(archive())
        reopen(path) { state ->
            val plugins = state.plugins
            plugins.install(first)
            assertFalse(plugins.installed.single { !it.builtIn }.enabled)
            plugins.enable(first, true)
            assertFails { plugins.install(readPluginArchive(archive(sdk = 2))) }
            for (invalid in listOf("let x = 1", "host.onMessageEdited(() => {})",
                "host.onMessageEdited(e => e.saveExtension({title: 10}))",
                "host.onMessageEdited(() => { throw new Error('test') })",
                "host.onMessageEdited(() => { while(true) {} })",
                "host.onMessageEdited(() => new Promise(() => {}))")) {
                assertFails { plugins.install(readPluginArchive(archive(invalid, version = "2"))) }
            }
            assertEquals(first.copy(enabled = true), plugins.installed.single { !it.builtIn })
        }
        reopen(path) { state ->
            val plugins = state.plugins
            assertEquals(first.copy(enabled = true), plugins.installed.single { !it.builtIn })
            plugins.install(readPluginArchive(archive(script.replace(" · ", " / "), version = "2")))
            val next = plugins.installed.single { !it.builtIn }
            assertTrue(next.enabled)
            assertEquals("2", next.version)
            plugins.enable(next, false)
        }
        reopen(path) { state ->
            val next = state.plugins.installed.single { !it.builtIn }
            assertFalse(next.enabled)
            assertEquals("2", next.version)
            state.plugins.uninstall(next)
        }
        reopen(path) { state -> assertTrue(state.plugins.installed.all { it.builtIn }) }
    }

    @Test
    fun closingTheSampleCancelsPendingWritesAndLeavesOtherSubscribersAlone() = runBlocking {
        val samples = ExperienceSamples()
        val chat = samples.chats.first()
        val pending = "host.onMessageEdited(async e => { await e.saveExtension({title:'旧'}); await new Promise(() => {}) })"
        val plugin = readPluginArchive(archive(pending)).copy(enabled = true)
        val runtime = TimelinePlugin(plugin)
        val listener = launch(start = CoroutineStart.UNDISPATCHED) { runtime.listen(samples.events, samples::chat) }
        assertTrue(chat.editMessage(chat.messages.single(), "未完成"))
        withTimeout(3000) { while (runtime.edits == 0) delay(10) }
        listener.cancelAndJoin()
        assertNull(chat.messages.single().extension(plugin.owner))
        val disabled = TimelinePlugin(plugin.copy(enabled = false))
        disabled.listen(samples.events, samples::chat)
        assertTrue(chat.editMessage(chat.messages.single(), "已停用"))
        assertEquals(2, samples.timelineEdits)
        assertEquals(0, disabled.edits)
    }

    @Test
    fun onlySampleEditsRunScriptsAndEachSharedNodeUpdatesOnce() = runBlocking {
        val samples = ExperienceSamples()
        val plugin = readPluginArchive(archive()).copy(enabled = true)
        val runtime = TimelinePlugin(plugin)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { runtime.listen(samples.events, samples::chat) }
        val chat = samples.chats.first()
        suspend fun edit(text: String) = assertTrue(chat.editMessage(chat.messages.single(), text))
        suspend fun until(done: () -> Boolean) = withTimeout(4000) { while (!done()) delay(10) }
        try {
            val original = chat.messages.single()
            edit(original.text)
            assertEquals(0, runtime.edits)
            edit("第一行\n第二行")
            until { chat.messages.single().extension(plugin.owner) != null }
            assertEquals(1, runtime.edits)
            for (branch in chat.branches) {
                assertEquals("1 · 第一行\n第二行", branch.messages.first().extension(plugin.owner))
            }
            edit("异常")
            until { runtime.error(chat) != null }
            assertNull(chat.messages.single().extension(plugin.owner))
            edit("继续")
            edit("最后")
            until { chat.messages.single().extension(plugin.owner) == "4 · 最后" }
            assertNull(runtime.error(chat))
            assertEquals(4, runtime.edits)
            assertEquals(4, samples.timelineEdits)
            assertNull(chat.lastRequest)
        } finally {
            job.cancelAndJoin()
        }
        edit("停止订阅")
        assertEquals(4, runtime.edits)
        assertNull(chat.messages.single().extension(plugin.owner))
    }
}
