package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.importPreset
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernMvuTest {
    @Test
    fun blocksCommitAsAUnitAndIgnoreIncompleteUserAndStoppedOutput() = runBlocking {
        val engine = TavernWorker("楼层")
        val data = buildJsonObject {
            putJsonArray("initvars") { add("power: 10\nbag: [a, b]\nport: [1, distance]") }
            putJsonArray("messages") {
                fun message(body: String, user: Boolean = false, stopped: Boolean = false) = addJsonObject {
                    put("user", user)
                    put("stopped", stopped)
                    put("text", "<UpdateVariable>$body</UpdateVariable>")
                    putJsonObject("data") {}
                }
                message("""[{"op":"delta","path":"/power","value":-2}]""")
                message("""<Analysis>ignore</Analysis><JSONPatch>[
                    {"op":"insert","path":"/bag/-","value":"c"},
                    {"op":"move","from":"/bag/1","to":"/bag/0"}]</JSONPatch>""")
                message("_.set('power', 8, 7); _.add('port', 2); _.remove('bag', 1); _.insert('bag', 'd');")
                message("""[{"op":"delta","path":"/power","value":10},{"op":"remove","path":"/missing"}]""")
                message("_.add('power', 3)", user = true)
                message("_.add('power', 3)", stopped = true)
                message("_.add('power', 4")
            }
        }.toString()
        try {
            engine.start(readTavernFrontend(), emptyList(), data)
            val frames = engine.frames()
            assertEquals(setOf("initial", "0", "1", "2", "applied"), frames.keys)
            assertEquals("""{"power":7,"bag":["b","c","d"],"port":[3,"distance"]}""", frames["2"].toString())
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
            "extensions":{"tavern_helper":{"scripts":[{"id":"voyage","content":"for (const type of ['character','global','script','preset']) if (!getVariables({type}).n) replaceVariables({n:1},{type})"}]}}}
        """.encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card, true))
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
            val scopes = state.tavern.session!!.input!!.getValue("scopes").jsonObject
            assertEquals(4, scopes.size)
            assertTrue(scopes.values.all { it.toString() == """{"n":1}""" })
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
                reply = "<UpdateVariable>_.add('power', -1)</UpdateVariable>"
                chat.regenerate(this, first.messages.last())
                assertEquals(9, state.power())
                assertEquals(preview.map { it.text }, sent.last().map { it.text })
                chat.select(first, first.messages.first().id)
                assertEquals(10, state.power())
                assertTrue(chat.editMessage(chat.messages.first(), "<UpdateVariable>_.add('power', 2)</UpdateVariable>"))
                chat.select(first)
                assertEquals(9, state.power())
                assertContains(state.tavern.session!!.snapshot!!, """"stat_data":{"power":9}""")
            }
            reopen(path) { state -> assertEquals(9, state.power()) }
        }
    }

    @Test
    fun stoppedReplyKeepsItsTextButNeverAppliesItsUpdateEvenAfterRestart() = withDatabase { path ->
        val received = CompletableDeferred<Unit>()
        val reply = "等待<UpdateVariable>_.add('power', -1)</UpdateVariable>"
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
