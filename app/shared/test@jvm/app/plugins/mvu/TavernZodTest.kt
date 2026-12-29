package io.github.kineks0_0.luminaweave.app.plugins.mvu

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.app.plugins.PluginLog
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.*

class TavernZodTest {
    @Test
    fun dynamicSchemaKeepsRootFieldsAndTransformsEachCommandOnce() = runBlocking {
        val script = TavernScript("schema", "schema", """
            let limit = 20
            registerMvuSchema(() => z.object({gold:z.number().max(limit).transform(n => n + 1)}))
            eventOn('mag_command_parsed', () => { limit = 6 })
            eventOn('mag_variable_updated', stat => { stat.extra = 'unexpected' })
            eventOn('mag_variable_update_ended', () => {})
        """, true)
        val worker = TavernWorker("动态规则")
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"variables":{},"initvars":["gold: 2\nextra: 保留"],
                "messages":[{"id":1,"data":{},"text":"<UpdateVariable>_.set('',{gold:4}); _.set('gold',8);</UpdateVariable>"}]}""")
            val frames = worker.frames()
            assertEquals(JsonPrimitive(3), frames["initial"]!!.jsonObject["gold"])
            assertEquals(JsonPrimitive(5), frames["0"]!!.jsonObject["gold"])
            assertEquals(JsonPrimitive("保留"), frames["0"]!!.jsonObject["extra"])
        } finally {
            worker.close()
        }
    }

    @Test
    fun invalidInitialFieldCanBeFixedWithoutResettingOtherValues() = runBlocking {
        val script = TavernScript("schema", "schema", """
            registerMvuSchema(z.object({name:z.string().default('默认'), mode:z.enum(['day','night'])}))
        """, true)
        val worker = TavernWorker("初始数据")
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"variables":{},"initvars":["name: 原名\nmode: bad"],
                "messages":[{"id":1,"data":{},"text":"<UpdateVariable>_.set('mode','day');</UpdateVariable>"}]}""")
            val frames = worker.frames()
            assertEquals("""{"name":"原名","mode":"bad"}""", frames["initial"].toString())
            assertEquals("""{"name":"原名","mode":"day"}""", frames["0"].toString())
        } finally {
            worker.close()
        }
    }

    @Test
    fun zodCreatesMissingPathsKeepsExtraKeysAndPassesAllCommandsToHooksOnce() = runBlocking {
        val script = TavernScript("schema", "schema", """
            registerMvuSchema(z.object({
                people: z.record(z.string(), z.object({name:z.string(), age:z.number().default(18)})).default({}),
                habits: z.array(z.string()).default(['早起','跑步']),
                bag: z.array(z.string()).optional()
            }))
            eventOn('mag_command_parsed', (data, cmds) => {
                if (cmds.map(c => c.type).join() !== 'set,set,insert,insert,set') return
                cmds[0].args[1] = '"陈序"'
                cmds.pop()
            })
        """, true)
        val text = """<UpdateVariable><JSONPatch>[
            {"op":"replace","path":"/people/NPC001/name","value":"未修改"},
            {"op":"replace","path":"/habits","value":"读书"},
            {"op":"insert","path":"/bag/-","value":"票"},
            {"op":"insert","path":"/extra","value":3}
        ]</JSONPatch></UpdateVariable>
        <UpdateVariable>_.set('extra', 4);</UpdateVariable>"""
        val worker = TavernWorker("缺失路径")
        try {
            worker.start(readTavernFrontend(), listOf(script),
                """{"variables":{},"messages":[{"id":1,"text":${JsonPrimitive(text)},"data":{}}]}""")
            val stat = worker.frames().getValue("0").jsonObject
            assertEquals("""{"NPC001":{"name":"陈序","age":18}}""", stat["people"].toString())
            assertEquals("""["早起","跑步"]""", stat["habits"].toString())
            assertEquals("""["票"]""", stat["bag"].toString())
            assertEquals(JsonPrimitive(3), stat["extra"])
        } finally {
            worker.close()
        }
    }

    @Test
    fun invalidInsertIsSkippedBetweenValidPatchesWithHooks() = runBlocking {
        val script = TavernScript("schema", "schema", """
            registerMvuSchema(z.object({
                hp: z.number().default(1),
                bag: z.record(z.string(), z.number()).default({})
            }))
            eventOn('mag_command_parsed', () => {})
        """, true)
        val text = """<UpdateVariable><JSONPatch>[
            {"op":"replace","path":"/hp","value":4},
            {"op":"insert","path":"/bag/item","value":null},
            {"op":"delta","path":"/hp","value":2}
        ]</JSONPatch></UpdateVariable>"""
        val worker = TavernWorker("逐条校验")
        try {
            val input = """{"variables":{},"messages":[{"id":1,"text":${JsonPrimitive(text)},"data":{}}]}"""
            worker.start(readTavernFrontend(), listOf(script), input)
            assertEquals("""{"hp":6,"bag":{}}""", worker.frames()["0"].toString())
        } finally {
            worker.close()
        }
    }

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
    fun schemaValidatesInitializationIndividualCommandsAndPageWrites() = withDatabase { path ->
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
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"schema","content":${JsonPrimitive(script)}}]}}}""".encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
            val chat = state.current
            val session = state.tavern.session!!
            state.tavern.refresh()
            assertEquals("""{"hp":8,"bag":{}}""", chat.active.tavernFrames.initial.toString())
            assertEquals("""{"hp":10,"bag":{}}""", chat.active.tavernFrames.stat(chat.messages.first()).toString())
            PluginLog.enable(true)
            try {
                val invalid = "<UpdateVariable>_.set('hp', 3); _.assign('bag', 'key', 'private-value');</UpdateVariable>"
                assertTrue(chat.editMessage(chat.messages.first(), chat.messages.first().text + invalid))
                state.tavern.refresh()
                val msg = chat.messages.first()
                assertEquals("""{"hp":3,"bag":{}}""", chat.active.tavernFrames.stat(msg).toString())
                assertTrue(PluginLog.entries.value.any { "stat_data.bag.key" in it.text })
                assertTrue(PluginLog.entries.value.none { "private-value" in it.text })
                assertFalse(session.apply(msg, """{"messages":{"0":{"stat_data":{"mode":"dusk"}}},"draft":"错误"}"""))
                assertTrue(chat.draft.isEmpty())
                assertEquals("""{"hp":3,"bag":{}}""", chat.active.tavernFrames.stat(msg).toString())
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
