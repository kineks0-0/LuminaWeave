package io.github.kineks0_0.luminaweave.app.plugins.mvu

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.exchange.importPreset
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.sdk.VariableInput
import io.github.kineks0_0.luminaweave.sdk.VariableMessage
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernMvuTest {
    @Test
    fun replayMacrosReadTheSameFloorOnAppendAndColdStart() = runBlocking {
        fun snapshot(count: Int, step: Int) = buildJsonObject {
            putJsonObject("variables") { put("step", step) }
            putJsonArray("initvars") { add("power: 10") }
            putJsonArray("messages") {
                repeat(count) { id ->
                    addJsonObject {
                        put("id", id)
                        put("text", """<UpdateVariable>
                            _.add('power', {{messageId}});
                            _.add('power', {{get_chat_variable::step}});
                            _.add('power', {{get_message_variable::stat_data.power}});
                        </UpdateVariable>""")
                        putJsonObject("data") {}
                    }
                }
            }
        }.toString()
        val plugin = readTavernFrontend()
        val live = TavernWorker("追加")
        val cold = TavernWorker("重开")
        try {
            live.start(plugin, emptyList(), snapshot(1, 1))
            live.update(snapshot(2, 1))
            cold.start(plugin, emptyList(), snapshot(2, 1))
            assertEquals(cold.frames(), live.frames())
            assertEquals(JsonPrimitive(44), live.frames().getValue("1").jsonObject["power"])
            live.update(snapshot(2, 2))
            assertEquals(JsonPrimitive(47), live.frames().getValue("1").jsonObject["power"])
        } finally {
            live.close()
            cold.close()
        }
    }

    @Test
    fun replayAppendsOnceAndInvalidatesEditedFloorsAndBranches() = runBlocking {
        fun snapshot(values: List<Int>, branch: String = "a", manual: Int? = null) = buildJsonObject {
            put("chatId", branch)
            putJsonObject("variables") {}
            putJsonArray("initvars") { add("power: 10") }
            putJsonArray("messages") {
                values.forEachIndexed { i, n ->
                    addJsonObject {
                        put("id", i)
                        put("text", "<UpdateVariable>_.add('power', $n);</UpdateVariable>")
                        putJsonObject("data") {
                            if (i == 0 && manual != null) putJsonObject("stat_data") { put("power", manual) }
                        }
                    }
                }
            }
        }.toString()
        val worker = TavernWorker("重放")
        val script = TavernScript("watch", "计数", """
            let count = 0
            eventOn(Mvu.events.VARIABLE_UPDATE_ENDED, async data => {
                await Promise.resolve()
                data.display_data.count = ++count
            })
        """, true)
        try {
            worker.start(readTavernFrontend(), listOf(script), snapshot(listOf(1)))
            val first = worker.frames()
            worker.update(snapshot(listOf(1)))
            assertEquals(first, worker.frames())
            worker.update(snapshot(listOf(1, 2)))
            val second = worker.frames()
            val details = second.getValue("details").jsonObject
            assertEquals(first.getValue("details").jsonObject["0"], details["0"])
            assertEquals(JsonPrimitive(2), details.getValue("1").jsonObject.getValue("display_data").jsonObject["count"])
            assertEquals(JsonPrimitive(13), second.getValue("1").jsonObject["power"])
            worker.update(snapshot(listOf(3, 2)))
            assertEquals(JsonPrimitive(15), worker.frames().getValue("1").jsonObject["power"])
            worker.update(snapshot(listOf(3, 2), manual = 20))
            assertEquals(JsonPrimitive(22), worker.frames().getValue("1").jsonObject["power"])
            worker.update(snapshot(listOf(3), branch = "b"))
            val rolled = worker.frames()
            assertEquals(JsonPrimitive(13), rolled.getValue("0").jsonObject["power"])
            assertFalse("1" in rolled || "1" in rolled.getValue("applied").jsonObject)
        } finally {
            worker.close()
        }
    }

    @Test
    fun bothEnginesRespectOriginalCommandAndPatchBoundaries() = runBlocking {
        val initial = "cash: 0\nbag: [a, b, c]\nname: {{user}}"
        val first = "<UpdateVariable>_.set('cash', 10); // 收入</UpdateVariable>"
        val ignored = """<UpdateVariable>
            _.add('cash', 1, 200);
            _.remove('name');
            _.insert('bag','d');
            <JSONPatch>[{"op":"delta","path":"/cash","value":300},{"op":"remove"}]</JSONPatch>
            <JSONPatch>[{"op":"copy","from":"/cash","path":"/name"},
                {"op":"move","from":"/cash","path":"/name"}]</JSONPatch>
        </UpdateVariable>"""
        val bare = """<UpdateVariable>[{"op":"delta","path":"/cash","value":100}]</UpdateVariable>"""
        val last = """<JSONPatch>[{"op":"test","path":"/cash","value":0},{"op":"delta","path":"/cash"},
            {"op":"delta","path":"/cash","value":1}]</JSONPatch>"""
        val invalid = """<JSONPatch>[{"op":"delta","path":"/cash","value":1},
            {"op":"remove","path":"/name"}]</JSONPatch>"""
        val text = first + ignored + bare + "<UpdateVariable>" + last
        val expected = """{"cash":11,"bag":["a","b","c"],"name":"旅人"}"""
        val native = MvuPlugin.engine(null).replay(VariableInput(listOf(initial), "旅人", "", listOf(
            VariableMessage(1, 0, text), VariableMessage(2, 0, invalid, strict = true)
        )))
        assertEquals(expected, native.changes[1].toString())
        assertEquals(mapOf(1 to listOf(first, last)), native.applied)
        val worker = TavernWorker("命令边界")
        try {
            worker.start(readTavernFrontend(), emptyList(), """{"user":"旅人","variables":{},"initvars":[${JsonPrimitive(initial)}],
                "messages":[{"id":1,"data":{},"text":${JsonPrimitive(text)}},
                {"id":2,"data":{},"strict":true,"text":${JsonPrimitive(invalid)}}]}""")
            val frames = worker.frames()
            assertEquals(expected, frames["0"].toString())
            assertEquals(buildJsonObject { putJsonArray("0") { add(first); add(last) } }, frames["applied"])
            assertNull(frames["1"])
        } finally {
            worker.close()
        }
    }

    @Test
    fun bothEnginesRespectMarkupOrderAndTolerateStructuredData() = runBlocking {
        val initial = "cash: 380\nname: ''"
        val text = """
            <think><UpdateVariable>_.set('cash', 800);</UpdateVariable></think>
            <UpdateVariable>
              <Analysis><JSONPatch>[{"op":"replace","path":"/cash","value":900}]</JSONPatch></Analysis>
              <JSONPatch>[{op:'replace',path:'cash',value:380,}]</JSONPatch>
              _.add('cash', 2);
            </UpdateVariable>
            <Json_patch>
              - op: replace
                path: /name
                value: 'A</Json_patch>B'
            </Json_patch>
            <JSONPatch>[{"op":"delta" "path":"/cash","value":1}]</JSONPatch>
            _.add('cash', 5);
            <UpdateVariable>_.add('cash', 10)</UpdateVariable>
        """.trimIndent()
        val expected = """{"cash":388,"name":"A</Json_patch>B"}"""
        val native = MvuPlugin.engine(null).replay(VariableInput(listOf(initial), "", "", listOf(VariableMessage(1, 0, text))))
        assertEquals(expected, native.changes[1].toString())
        assertEquals(4, native.applied.getValue(1).size)
        val worker = TavernWorker("更新顺序")
        try {
            worker.start(readTavernFrontend(), emptyList(), """{"variables":{},"initvars":[${JsonPrimitive(initial)}],
                "messages":[{"id":1,"data":{},"text":${JsonPrimitive(text)}}]}""")
            assertEquals(expected, worker.frames()["0"].toString())
            assertEquals(4, worker.frames()["applied"]!!.jsonObject["0"]!!.jsonArray.size)
        } finally {
            worker.close()
        }
    }

    @Test
    fun skipsInvalidOperationsAndIgnoresIncompleteUserAndStoppedOutput() = runBlocking {
        val engine = TavernWorker("楼层")
        val data = buildJsonObject {
            putJsonArray("initvars") { add("power: 10\nbag: [a, b, '\$__META_EXTENSIBLE__\$']\nport: [1, distance]") }
            putJsonArray("messages") {
                fun message(body: String, user: Boolean = false, stopped: Boolean = false) = addJsonObject {
                    put("user", user)
                    put("stopped", stopped)
                    put("text", "<UpdateVariable>$body</UpdateVariable>")
                    putJsonObject("data") {}
                }
                message("""<JSONPatch>[{"op":"delta","path":"/power","value":-2}]</JSONPatch>""")
                message("""<Analysis>ignore</Analysis><JSONPatch>[
                    {"op":"insert","path":"/bag/-","value":"c"},
                    {"op":"move","from":"/bag/1","to":"/bag/0"}]</JSONPatch>""")
                message("_.set('power', 8, 7); _.add('port', 2); _.remove('bag', 1); _.insert('bag', 'd');")
                message("""<JSONPatch>[
                    {"op":"delta","path":"/power","value":10},
                    {"op":"remove","path":"/missing"},
                    {"op":"delta","path":"/power","value":1}]</JSONPatch>""")
                message("_.add('power', 3)", user = true)
                message("_.add('power', 3)", stopped = true)
                message("_.add('power', 4")
                message("""[{"op":"replace","path":"/missing","value":1}]""")
                message("""[{"op":"delta","path":"/power","value":1},{"op":"test","path":"/power","value":0}]""")
            }
        }.toString()
        try {
            engine.start(readTavernFrontend(), emptyList(), data)
            val frames = engine.frames()
            assertEquals(setOf("initial", "0", "1", "2", "3", "applied"), frames.keys)
            assertEquals(JsonPrimitive(18), frames.getValue("3").jsonObject["power"])
            assertEquals("""{"power":7,"bag":["a","c","d"],"port":[3,"distance"]}""", frames["2"].toString())
            engine.update(data)
            assertEquals(frames, engine.frames())
            assertTrue(engine.drain().isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun scopedVariablesSurviveRestartAndFollowTheSelectedCharacter() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"航海","description":"记录","first_mes":"登船",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"voyage","content":"for (const type of ['character','global','script','preset']) if (!getVariables({type}).n) replaceVariables({n:1},{type})"}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.tavern.refresh()
                state.tavern.refresh()
                val names = setOf("script:voyage", "global", "character", "preset")
                assertEquals(names, state.current.active.tavernFrames.scopes.keys)
                state.start(state.chats.last().role)
                state.tavern.refresh()
                assertEquals(setOf("global", "preset"), state.current.active.tavernFrames.scopes.keys)
            }
            reopen(path) { state ->
                state.open(state.chats.first { it.role.title == "航海" })
                val scopes = state.tavern.session!!.prepareInput()!!.getValue("scopes").jsonObject
                assertEquals(4, scopes.size)
                assertTrue(scopes.values.all { it.toString() == """{"n":1}""" })
            }
        }
    }

    @Test
    fun initialAndUpdatedVariablesFollowBranchRevisionAndRestart() = withDatabase { path ->
        val sent = mutableListOf<List<PromptPart>>()
        var reply = "上山<UpdateVariable>_.add('power', -3);</UpdateVariable>"
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                onSent()
                sent.add(parts)
                reply.chunked(5).forEach(onText)
                return null
            }
        }
        val card = readCharacterCard("""{"name":"导游","description":"山路 {{get_message_variable::stat_data.power}}","first_mes":"出发 {{get_message_variable::stat_data.power}}",
            "character_book":{"name":"步数","entries":[
              {"comment":"[initvar]","enabled":true,"constant":true,"content":"power: 10"},
              {"comment":"[mvu_update]","enabled":true,"constant":true,"content":"规则 {{format_message_variable::stat_data}}"}
            ]}}
        """.encodeToByteArray())
        suspend fun AppState.power(): Int {
            withTimeout(5000) { while (current.busy) delay(10) }
            tavern.refresh()
            return current.active.tavernFrames.stat(current.messages.last())!!.getValue("power").jsonPrimitive.int
        }
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card, true))
                val chat = state.current
                chat.rename("山路")
                val model = ChatModel("test", "service", "test-model", 4096, 512)
                state.configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
                val preset = importPreset("""{"main_prompt":"预设 {{get_message_variable::stat_data.power}}","name":"山路"}""")
                state.selectPreset(state.addPreset(preset.title, preset.defaults))
                assertEquals(10, state.power())
                chat.draft = "继续 {{get_message_variable::stat_data.power}}"
                val preview = chat.preview.parts
                assertTrue(preview.any { it.text == "预设 10" })
                assertTrue(preview.any { it.text == "继续 10" })
                assertTrue(preview.any { "山路 10" in it.text })
                assertEquals(1, preview.count { "power: 10" in it.text })
                chat.send(this)
                repeat(2) { assertEquals(7, state.power()) }
                assertEquals(preview, sent.single())
                val next = chat.buildPrompt(input = "继续")
                assertTrue(next.any { "规则 power: 7" in it.text })
                assertTrue(next.any { it.text == "出发 10" })
                assertTrue(next.any { it.text == "上山" })
                assertFalse(next.any { "<UpdateVariable>" in it.text })
                val first = chat.active
                assertEquals(reply, first.messages.last().text)
                reply = "<UpdateVariable>_.add('power', -1);</UpdateVariable>"
                chat.regenerate(this, first.messages.last())
                assertEquals(9, state.power())
                assertEquals(preview.map { it.text }, sent.last().map { it.text })
                chat.select(first, first.messages.first().id)
                assertEquals(10, state.power())
                assertTrue(chat.editMessage(chat.messages.first(), "<UpdateVariable>_.add('power', 2);</UpdateVariable>"))
                chat.select(first)
                assertEquals(9, state.power())
                assertContains(state.tavern.session!!.snapshot!!.json, """"stat_data":{"power":9}""")
            }
            reopen(path) { state -> assertEquals(9, state.power()) }
        }
    }

    @Test
    fun stoppedReplyKeepsItsTextButNeverAppliesItsUpdateEvenAfterRestart() = withDatabase { path ->
        val received = CompletableDeferred<Unit>()
        val reply = "等待<UpdateVariable>_.add('power', -1);</UpdateVariable>"
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                onSent()
                onText(reply)
                received.complete(Unit)
                awaitCancellation()
            }
        }
        val card = readCharacterCard("""{"name":"巡航","description":"轮船","first_mes":"出发",
            "character_book":{"name":"进度","entries":[{"comment":"[initvar]","enabled":false,"content":"power: 5"}]}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card, true))
                val chat = state.current
                val model = ChatModel("test", "service", "test-model", 4096, 512)
                state.configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
                chat.draft = "下一步"
                chat.send(this)
                withTimeout(5000) { received.await() }
                state.tavern.refresh()
                assertTrue(chat.messages.last().interrupted)
                assertNull(chat.active.tavernFrames.stat(chat.messages.last()))
                chat.stop()
                state.tavern.refresh()
                assertEquals(reply, chat.messages.last().text)
                assertEquals("""{"power":5}""", chat.active.tavernFrames.stat(chat.messages.last()).toString())
            }
            reopen(path) { state ->
                state.tavern.refresh()
                val chat = state.current
                assertEquals(reply, chat.messages.last().text)
                assertEquals("""{"power":5}""", chat.active.tavernFrames.stat(chat.messages.last()).toString())
            }
        }
    }
}
