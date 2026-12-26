package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.snapshotFlow
import io.github.kineks0_0.luminaweave.app.plugins.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernWorkerTest {
    @Test
    fun lateBrowserScriptsReceiveOnlyTheActiveGenerationStart() = runBlocking {
        val branch = Branch(1, emptyList())
        for ((mode, end) in listOf("normal" to "generation_ended", "regenerate" to "generation_stopped")) {
            val live = async(start = CoroutineStart.UNDISPATCHED) { branch.scriptEvents.take(3).toList() }
            branch.tavernEvent("generation_started", JsonPrimitive(mode))
            branch.tavernEvent("stream_token_received", JsonPrimitive("text"))
            val late = async(start = CoroutineStart.UNDISPATCHED) { branch.scriptEvents.take(2).toList() }
            val page = async(start = CoroutineStart.UNDISPATCHED) { branch.tavernEvents.first() }
            branch.tavernEvent(end)
            val start = JsonArray(listOf(JsonPrimitive("generation_started"), JsonPrimitive(mode)))
            val token = JsonArray(listOf(JsonPrimitive("stream_token_received"), JsonPrimitive("text")))
            val finish = JsonArray(listOf(JsonPrimitive(end)))
            withTimeout(3000) {
                assertEquals(listOf(start, finish), late.await())
                assertEquals(finish, page.await())
                assertEquals(listOf(start, token, finish), live.await())
            }
            assertNull(branch.generationStart)
        }
    }

    @Test
    fun versionedModulesUseTheBundledLibraries() = runBlocking {
        val script = TavernScript("modules", "依赖", """
            import {get, clamp} from 'https://cdn.jsdelivr.net/npm/lodash-es@4.17.21/+esm'
            import JSON5 from 'https://esm.sh/json5@2.2.3?bundle'
            import {jsonrepair} from 'jsonrepair'
            import {applyPatch} from 'fast-json-patch'
            import {parse} from 'yaml'
            const data = JSON5.parse("{n:1,}")
            applyPatch(data, [{op:'replace', path:'/n', value:parse('n: 9').n}])
            insertOrAssignVariables({result:clamp(get(data,'n'),0,7), valid:JSON.parse(jsonrepair('{ok:true}')).ok})
        """, true)
        assertFalse(script.browser)
        assertTrue(script.copy(code = "import {ref} from 'vue'").browser)
        val worker = TavernWorker("依赖")
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"variables":{},"messages":[]}""")
            val chat = worker.drain().single().getValue("chat").jsonObject
            assertEquals(JsonPrimitive(7), chat["result"])
            assertEquals(JsonPrimitive(true), chat["valid"])
        } finally {
            worker.close()
        }
    }

    @Test
    fun cardsKeepScriptOrderAndDisabledFolders() {
        val scripts = readTavernHelper("""{"data":{"extensions":{"tavern_helper":{"scripts":[
            {"type":"folder","enabled":false,"scripts":[{"id":"child","content":"f()"}]},
            {"id":"dom","content":"document.title = 'page'"},
            {"id":"module","content":"import 'https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate@master/artifact/bundle.js'"}
        ]}}}}""").scripts
        assertEquals(listOf("child", "dom", "module"), scripts.map { it.id })
        assertFalse(scripts.first().enabled)
        assertTrue(scripts[1].browser)
        assertFalse(scripts[2].browser)
    }

    @Test
    fun importedButtonsCanBeReadDuringSessionObservation() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"船员","first_mes":"出航","description":"向导",
            "extensions":{"tavern_helper":{"scripts":[{"id":"trip","content":"eventOnButton('登船', () => {})",
            "button":{"enabled":true,"buttons":[{"name":"登船","visible":true},{"name":"靠岸","visible":false}]}}]}}}
        """.encodeToByteArray())
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            val buttons = snapshotFlow { state.tavern.session?.buttons }.first()
            assertEquals(listOf("登船"), buttons?.get("trip"))
        }
    }

    @Test
    fun scriptActivationAndSwitchesAreScopedToTheChat() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"港口","description":"海路","first_mes":"登船",
            "extensions":{"tavern_helper":{"scripts":[{"id":"port","name":"码头","enabled":true,
            "content":"insertOrAssignVariables({port:'east'})"}]}}}""".encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card, true))
            state.tavern.refresh()
            val chat = state.current
            assertEquals("east", chat.storyVariables["port"])
            val old = state.tavern.session!!
            val script = chat.role.tavernScripts.single()
            state.plugins.setScriptEnabled(chat, script, false)
            state.tavern.refresh()
            assertTrue(state.tavern.session!!.scripts.isEmpty())
            state.sendFirstMessage()
            state.start(chat.role)
            assertNotEquals(chat.id, state.current.id)
            assertTrue(state.plugins.scriptEnabled(state.current, script))
            assertFalse(old.apply(null, """{"chat":{"port":"wrong"}}"""))
            state.open(chat)
        }
        reopen(path) { state ->
            val chat = state.current
            assertFalse(state.plugins.scriptEnabled(chat, chat.role.tavernScripts.single()))
            assertEquals("east", chat.storyVariables["port"])
        }
    }

    @Test
    fun scriptSignalsReachPagesWithoutReplayingButtonsOrLocalListeners() = withDatabase { path ->
        val code = """
            replaceScriptButtons([{name:'启程'}])
            eventOn('route', () => triggerSlash('/incvar visits'))
            eventOnButton('启程', () => eventEmit('route', '东'))
        """
        val card = readCharacterCard("""{"name":"领航员","first_mes":"码头","description":"航线",
            "extensions":{"tavern_helper":{"scripts":[{"id":"port","content":${JsonPrimitive(code)}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card, true))
                state.panel = null
                state.tavern.refresh()
                val session = assertNotNull(state.tavern.session)
                val page = async(start = CoroutineStart.UNDISPATCHED) { session.branch.tavernEvents.first() }
                state.tavern.click(session, "port", "启程")
                val signal = withTimeout(3000) { page.await() }
                assertEquals(listOf(JsonPrimitive("route"), JsonPrimitive("东")), signal.drop(2))
                assertEquals("1", state.current.storyVariables["visits"])
            }
        }
    }

    @Test
    fun readyCallbacksKeepTheirOwnerAndFailedModulesLeaveNoListeners() = runBlocking {
        val worker = TavernWorker("生命周期")
        val code = """
            const id = getScriptId()
            $(() => $(() => insertOrAssignVariables({['ready_'+id]:getScriptId()})))
            addEventListener('DOMContentLoaded', async () => {
                await Promise.resolve()
                insertOrAssignVariables({['dom_'+id]:getScriptId()})
            })
            addEventListener('load', () => insertOrAssignVariables({['load_'+id]:getScriptId()}))
            addEventListener('tick', () => insertOrAssignVariables({['tick_'+id]:getScriptId()}), {once:true})
        """
        val scripts = listOf("a","broken","b").map {
            TavernScript(it, it, if (it == "broken") code + "\nthrow Error('初始化中断')" else code, true)
        }
        try {
            worker.start(readTavernFrontend(), scripts, """{"messages":[],"variables":{}}""")
            worker.event("tick")
            val data = worker.drain().flatMap { it.getValue("chat").jsonObject.entries }.associate { it.key to it.value }
            val expected = buildMap {
                for (id in listOf("a","b")) for (event in listOf("ready","dom","load","tick")) {
                    put("${event}_$id", JsonPrimitive(id))
                }
            }
            assertEquals(expected, data)
            worker.event("tick")
            assertTrue(worker.drain().isEmpty())
        } finally {
            worker.close()
        }
    }

    @Test
    fun sameNamedButtonsAndAsyncRequestListenersUseTheirOwnScript() = runBlocking {
        val engine = TavernWorker("航线")
        val code = """
            appendInexistentScriptButtons([{name:'登船'}, {name:'登船'}])
            await updateScriptButtonsWith(async list => [...list, {name:'退票', visible:false}])
            eventOnButton('登船', async () => {
                await createChatMessages([{role:'user', message:getScriptId()}])
                await triggerSlash('/trigger')
            })
            eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
                await Promise.resolve()
                request.messages[0].content += getScriptId()
            })
        """
        try {
            val scripts = listOf("a", "b").map { TavernScript(it, it, code, true) }
            engine.start(readTavernFrontend(), scripts, """{"variables":{},"messages":[]}""")
            val buttons = engine.drain().flatMap { it.getValue("buttons").jsonObject.entries }.associate { it.key to it.value }
            assertEquals(setOf("a", "b"), buttons.keys)
            for (value in buttons.values) assertEquals(
                """[{"name":"登船","visible":true},{"name":"退票","visible":false}]""", value.toString())
            engine.event("script_button_a:登船")
            assertEquals("""{"send":"a","trigger":true}""", engine.drain().single().toString())
            val payload = Json.parseToJsonElement("""{"messages":[{"role":"user","content":"航线"}]}""").jsonObject
            assertEquals("""[{"role":"user","content":"航线ab"}]""", engine.prepareRequest(payload).toString())
            assertTrue(engine.drain().isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun moduleAndEventsRunWithoutWebView() = runBlocking {
        val plugin = readTavernFrontend()
        val engine = TavernWorker("测试")
        val scripts = listOf(TavernScript("trip", "行程", """
            import lodash from 'lodash'
            export const step = lodash.clamp(3, 0, 2)
            $(async () => {
                await waitGlobalInitialized('Mvu')
                insertOrAssignVariables({start: step})
                eventOn(tavern_events.MESSAGE_RECEIVED, i => {
                    insertOrAssignVariables({reply: getChatMessages(i)[0].message})
                })
            })
        """, true))
        val start = """{"chatId":"1:1","variables":{},"messages":[]}"""
        try {
            engine.start(plugin, scripts, start)
            assertEquals("""[{"chat":{"start":2}}]""", engine.drain().toString())
            val next = start.replace("[]", """[{"id":1,"text":"出发","data":{}}]""")
            engine.update(next)
            assertEquals("""[{"chat":{"reply":"出发"}}]""", engine.drain().toString())
            engine.update(next)
            assertTrue(engine.drain().isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun mvuSetterSharesDisplayChangesAndOnlyRecursesOnRequest() = runBlocking {
        val worker = TavernWorker("状态栏")
        val script = TavernScript("status", "联动", """
            const seen = []
            eventOn(Mvu.events.SINGLE_VARIABLE_UPDATED, async (stat, path, old, value) => {
                seen.push([path, old, value])
                if (path === 'hp') await Mvu.setMvuVariable({stat_data:stat}, 'hero.mp', 7, {reason:'联动'})
            })
            eventOn('check', async () => {
                const data = await Mvu.parseMessage("_.add('hp', -1);", {stat_data:{hp:5, hero:{mp:[3,'魔力']}}})
                const display = Mvu.getMvuVariable(data, 'hero.mp', {category:'display'})
                const delta = Mvu.getMvuVariable(data, 'hero.mp', {category:'delta'})
                const missing = await Mvu.setMvuVariable(data, 'hero.unknown', 0)
                await Mvu.setMvuVariable(data, 'hero.mp', 8, {is_recursive:true})
                insertOrAssignVariables({seen, display, delta, missing, hero:data.stat_data.hero})
            })
        """, true)
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"messages":[{"id":1,"text":"状态","data":{}}],"variables":{}}""")
            worker.event("check")
            val chat = worker.drain().single().getValue("chat").jsonObject
            assertEquals("""[["hp",5,4],["hero.mp",7,8]]""", chat["seen"].toString())
            assertEquals(JsonPrimitive("3->7 (联动)"), chat["display"])
            assertEquals(chat["display"], chat["delta"])
            assertEquals(JsonPrimitive(false), chat["missing"])
            assertEquals("""{"mp":[8,"魔力"]}""", chat["hero"].toString())
        } finally {
            worker.close()
        }
    }

    @Test
    fun eventsWorldBooksAndOpeningSelectionUseTheCurrentSession() = runBlocking {
        val worker = TavernWorker("会话")
        val data = """{"chatId":"9:1","variables":{},"swipe":0,"swipes":["登船","返航"],
            "messages":[{"id":8,"text":"登船","data":{}}],
            "initvars":["<initvar>\ndistance: 3\n</initvar>"],
            "books":[{"name":"航线","sources":["Character"],"entries":[{"name":"码头","content":"起点"}]}]}"""
        val script = TavernScript("route", "航线", """
            const {primary} = await getCharWorldbookNames('current')
            const [entry] = await getWorldbook(primary)
            const [opening] = getChatMessages("0", { include_swipes: true })
            const order = []
            for (const name of ['GENERATION_STARTED', 'STREAM_TOKEN_RECEIVED', 'GENERATION_ENDED']) {
                eventOn(tavern_events[name], arg => order.push(arg))
            }
            eventOn(tavern_events.GENERATION_ENDED, async () => {
                const next = await Mvu.parseMessage("<UpdateVariable>_.add('distance',2);</UpdateVariable>", Mvu.getCurrentMvuData())
                if (Mvu.getMvuVariable(next, 'distance', {category:'delta'}) !== '3->5') throw Error('delta')
                if (substitudeMacros('{{get_message_variable::stat_data.distance}}') !== '3') throw Error('macro')
                await Mvu.setMvuVariable(next, 'distance', 6)
                if (Mvu.getMvuVariable(next, 'distance') !== 6 || Mvu.getCurrentMvuData().stat_data.distance !== 3) throw Error("parse")
                await Mvu.replaceCurrentMvuData(next)
                insertOrAssignVariables({entry:entry.content, name:opening.swipes[1], order})
                await setChatMessages([{message_id:0, swipe_id:1}])
                await createChatMessages([{role:'user',message:'齐备'}])
                await triggerSlash('/trigger')
            })
        """, true)
        try {
            worker.start(readTavernFrontend(), listOf(script), data)
            worker.event("generation_started", JsonArray(listOf(JsonPrimitive("normal"))))
            worker.event("stream_token_received", JsonArray(listOf(JsonPrimitive("文字"))))
            worker.event("generation_ended", JsonArray(listOf(JsonPrimitive(2))))
            val actions = worker.drain()
            assertEquals("6", actions.first().getValue("messages").jsonObject.getValue("0")
                .jsonObject.getValue("stat_data").jsonObject["distance"].toString())
            assertEquals("""{"entry":"起点","name":"返航","order":["normal","文字",2]}""",
                actions.firstNotNullOf { it["chat"] }.toString())
            assertEquals(1, actions.firstNotNullOf { it["opening"] }.jsonPrimitive.int)
            assertEquals("齐备", actions.single { "send" in it }["send"]!!.jsonPrimitive.content)
        } finally {
            worker.close()
        }
    }
    @Test
    fun eachListenerUsesItsOwnScriptDataAndDoesNotResetTheFloor() = runBlocking {
        val js = TavernWorker("变量")
        val source = """eventOn('step', async () => {
            const v = getVariables({type:'script'})
            const data = {stat_data:{hp:4}}
            if (!(await Mvu.reloadInitVar(data)) || await Mvu.reloadInitVar(data)) throw Error('reload')
            replaceVariables({index:v.index+1, hp:data.stat_data.hp}, {type:'script'})
        })"""
        try {
            js.start(readTavernFrontend(), listOf("a", "b").map { TavernScript(it, it, source, true) },
                """{"messages":[],"variables":{},"initvars":["hp: 5"],"scopes":{"script:a":{"index":0},"script:b":{"index":10}}}""")
            js.event("step")
            val vars = js.drain().flatMap { it.getValue("scopes").jsonObject.entries }.associate { it.key to it.value }
            assertEquals("""{"index":1,"hp":4}""", vars["script:a"].toString())
            assertEquals("""{"index":11,"hp":4}""", vars["script:b"].toString())
        } finally {
            js.close()
        }
    }

    @Test
    fun cardProvidedParserTakesPrecedenceAndDoesNotFallBackOnRejection() = runBlocking {
        val js = TavernWorker("自带 MVU")
        val script = TavernScript("mvu", "MVU", """
            initializeGlobal('Mvu', {...Mvu, async parseMessage(text, data) {
                if (text.includes('skip')) throw Error('skip')
                data.stat_data.hp += 3
                return data
            }})
        """, true)
        val data = """{"variables":{},"initvars":["hp: 5"],"messages":[
            {"id":1,"data":{},"text":"<UpdateVariable>_.add('hp',1);</UpdateVariable>"},
            {"id":2,"data":{},"text":"skip<UpdateVariable>_.add('hp',1);</UpdateVariable>"}
        ]}"""
        try {
            js.start(readTavernFrontend(), listOf(script), data)
            assertEquals("""{"hp":8}""", js.frames()["0"].toString())
            assertNull(js.frames()["1"])
            js.update(data)
            assertEquals("""{"hp":8}""", js.frames()["0"].toString())
        } finally {
            js.close()
        }
    }
}
