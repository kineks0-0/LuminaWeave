package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.plugin.TavernScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.*

class TavernZodTest {
    @Test
    fun realZodProvidesNamespaceAndModuleImports() = runBlocking {
        val worker = TavernWorker("校验")
        try {
            val script = TavernScript("z", "schema", """
                import { z as lib } from 'https://esm.sh/zod@4'
                const obj = lib.object({max: z.coerce.number().prefault('80')})
                if (!(obj instanceof z.z.ZodObject)) throw Error('namespace')
                insertOrAssignVariables(obj.parse({}))
            """, true)
            worker.start(readTavernFrontend(), listOf(script), """{"messages":[],"variables":{}}""")
            assertEquals("""[{"chat":{"max":80}}]""", worker.drain().toString())
        } finally {
            worker.close()
        }
    }

    @Test
    fun schemaValidatesInitializationWholeUpdatesAndPageWrites() = withDatabase { path ->
        // 与会话的快照监听在同一线程编辑消息和刷新变量。
        withContext(Dispatchers.Main.immediate) { verifySchema(path) }
    }

    private suspend fun verifySchema(path: String) {
        val script = """import { registerMvuSchema as register } from 'https://cdn.jsdelivr.net/gh/StageDog/tavern_resource/dist/util/mvu_zod.js'
            export const Schema = z.object({
                hp: z.coerce.number().transform(n => _.clamp(n, 0, 10)).prefault('8'),
                bag: z.record(z.string(), z.number()).prefault({}),
                mode: z.enum(['day','night']).optional()
            })
            $(() => register(Schema))"""
        val card = readCharacterCard("""{"name":"海图","description":"航行","first_mes":"<UpdateVariable>_.add('hp', 4);</UpdateVariable>",
            "extensions":{"tavern_helper":{"scripts":[{"id":"schema","content":${JsonPrimitive(script)}}]}}}""".encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card, true))
            val chat = state.current
            val session = state.tavern.session!!
            state.tavern.refresh()
            assertEquals("""{"hp":8,"bag":{}}""", chat.active.tavernFrames.initial.toString())
            assertEquals("""{"hp":10,"bag":{}}""", chat.active.tavernFrames.stat(chat.messages.first()).toString())
            PluginLog.enable(true)
            try {
                val invalid = "<UpdateVariable>_.set('hp', 3); _.assign('bag', 'key', 'private-value')</UpdateVariable>"
                assertTrue(chat.editMessage(chat.messages.first(), chat.messages.first().text + invalid))
                state.tavern.refresh()
                val msg = chat.messages.first()
                assertEquals("""{"hp":10,"bag":{}}""", chat.active.tavernFrames.stat(msg).toString())
                assertTrue(PluginLog.entries.value.any { "stat_data.bag.key" in it.text })
                assertTrue(PluginLog.entries.value.none { "private-value" in it.text })
                assertFalse(session.apply(msg, """{"messages":{"0":{"stat_data":{"mode":"dusk"}}},"draft":"错误"}"""))
                assertTrue(chat.draft.isEmpty())
                assertEquals("""{"hp":10,"bag":{}}""", chat.active.tavernFrames.stat(msg).toString())
                assertTrue(session.apply(msg, """{"messages":{"0":{"stat_data":{"hp":"6"}}},"draft":"下一步"}"""))
                state.tavern.refresh()
                assertEquals("""{"hp":6,"bag":{}}""", chat.active.tavernFrames.stat(msg).toString())
                assertEquals("下一步", chat.draft)
            } finally {
                PluginLog.enable(false)
            }
        }
        reopen(path) { state ->
            state.tavern.refresh()
            val chat = state.current
            assertEquals("""{"hp":6,"bag":{}}""", chat.active.tavernFrames.stat(chat.messages.first()).toString())
        }
    }
}
