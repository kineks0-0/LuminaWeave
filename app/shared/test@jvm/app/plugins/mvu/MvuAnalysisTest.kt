package io.github.kineks0_0.luminaweave.app.plugins.mvu

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.plugins.request.requestMvu
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.MvuOptions
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.RequestStrategy
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernRow
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class MvuAnalysisTest {
    private class Model : ChatClient {
        val turns = mutableListOf<List<PromptPart>>()
        val requests = mutableListOf<List<PromptPart>>()
        val analysisModels = mutableListOf<String>()
        var waitForResult: CompletableDeferred<Unit>? = null
        var update = "<UpdateVariable>_.add('gold', 100);</UpdateVariable>"
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
            retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
            onReasoning: ((String) -> Unit)?): Int? {
            onSent()
            turns.add(parts)
            onText("获得一百金币。")
            return null
        }
        override suspend fun mvu(service: ChatService, model: ChatModel, parts: List<PromptPart>, format: MvuFormat): String {
            analysisModels.add(model.id)
            requests.add(parts)
            waitForResult?.await()
            return update
        }
    }

    private suspend fun AppState.setup(script: String = "") {
        val card = readCharacterCard("""{"name":"向导","description":"金币 {{get_message_variable::stat_data.gold}}",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"crew","content":${JsonPrimitive(script)}}]}},
            "first_mes":"到达码头。","character_book":{"name":"航线","entries":[
            {"comment":"[initvar]","enabled":false,"content":"gold: 20"},
            {"comment":"[mvu_plot]","enabled":true,"constant":true,"content":"剧情专用"},
            {"comment":"[mvu_update]","enabled":true,"constant":true,"content":"更新专用"}
            ]}}""".encodeToByteArray())
        plugins.enableTavern(true)
        assertTrue(saveCharacter(card.copy(allowCardScripts = true), true))
        current.rename("航程")
        panel = null
        mvu.storage.put("separate:${current.preset.id}", "true")
        assertTrue(current.separateMvu)
        tavern.refresh()
    }

    private fun AppState.connect() {
        val model = ChatModel("test", "service", "test-model", 4096, 512)
        configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
    }

    private suspend fun AppState.gold(expected: Int) {
        withTimeout(5000) { while (current.busy || current.active.analysis != null) delay(5) }
        tavern.refresh()
        assertNull(tavern.error)
        val stat = current.active.tavernFrames.stat(current.messages.last())
        assertEquals(JsonPrimitive(expected), stat?.get("gold"), current.active.analysisError ?: current.notice)
    }

    @Test
    fun repairCannotAddToAFieldRemovedByTheEndHook() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup("""
                    eventOn('mag_variable_updated', stat => { stat.count = (stat.count || 0) + 1 })
                    eventOn('mag_variable_update_ended', ({stat_data:s}) => { if (s.gold <= 0) delete s.gold })
                """)
                state.connect()
                val chat = state.current
                chat.draft = "出发"
                chat.send(this)
                state.gold(20)
                client.update = "<UpdateVariable>_.add('gold', -10); _.add('gold', -10);</UpdateVariable>"
                state.mvu.start(chat)
                chat.active.analysis!!.join()
                val stat = chat.active.tavernFrames.stat(chat.messages.last())
                assertEquals("""{"count":2}""", stat.toString())
                client.update = "<UpdateVariable>_.add('gold', 5);</UpdateVariable>"
                state.mvu.start(chat, correction = "补发")
                chat.active.analysis!!.join()
                assertNotNull(chat.active.analysisError)
                assertNull(chat.active.analysisPreview)
                assertEquals(stat, chat.active.tavernFrames.stat(chat.messages.last()))
            }
        }
    }

    @Test
    fun confirmationRejectsChangesToThePreviewAfterSwitchingScripts() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup("registerMvuSchema(z.object({gold:z.number().transform(n => Math.min(n,100))}))")
                state.connect()
                val chat = state.current
                chat.draft = "出发"
                chat.send(this)
                state.gold(20)
                state.mvu.start(chat, correction = "追加奖励")
                state.gold(20)
                assertEquals(JsonPrimitive(100), chat.active.analysisPreview?.after?.get("gold"))
                state.plugins.setScriptEnabled(chat, chat.role.tavernScripts.single(), false)
                state.mvu.confirm(chat)
                state.gold(20)
                assertNotNull(chat.active.analysisError)
                assertNull(chat.story?.update(chat.messages.last()))
                assertEquals(1, client.requests.size)
            }
        }
    }

    @Test
    fun correctionRejectsPartialUpdatesWhileNormalReplayKeepsValidCommands() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup("registerMvuSchema(z.object({gold:z.number()}))")
                state.connect()
                val chat = state.current
                chat.draft = "出发"
                chat.send(this)
                state.gold(20)
                client.update = """<JSONPatch>[{"op":"delta","path":"/gold","value":2},
                    {"op":"delta","path":"/missing","value":3}]</JSONPatch>"""
                for (enabled in listOf(true, false)) {
                    state.plugins.setScriptEnabled(chat, chat.role.tavernScripts.single(), enabled)
                    state.mvu.start(chat, correction = "追加奖励")
                    state.gold(20)
                    assertNotNull(chat.active.analysisError)
                    assertNull(chat.active.analysisPreview)
                }
                state.mvu.start(chat)
                state.gold(22)
                assertNull(chat.active.analysisError)
            }
        }
    }

    @Test
    fun draftOnlyAdapterCannotAppendOrRequestGeneration() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.setup()
                val bundled = state.current.tavernFrontend!!
                val manifest = Json.parseToJsonElement(bundled.manifest).jsonObject
                val permissions = manifest.getValue("declarations").jsonArray.filterNot {
                    it.jsonObject["name"] == JsonPrimitive(TavernSend)
                }
                val old = JsonObject(manifest + ("declarations" to JsonArray(permissions)))
                state.plugins.install(bundled.copy(manifest = old.toString()))
                val session = state.tavern.session!!
                val opening = state.current.messages.first()
                assertTrue(session.apply(opening, """{"draft":"留作草稿"}"""))
                assertFalse(session.apply(opening, """{"send":"禁止发送","trigger":true}"""))
                assertEquals("留作草稿", state.current.draft)
                assertEquals(listOf(opening), state.current.messages.toList())
            }
        }
    }

    @Test
    fun sendWithoutGenerationPersistsIndependentlyOfTheDraft() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.setup()
                state.current.draft = "稍后再写"
                val session = state.tavern.session!!
                val send = buildJsonObject { put("send", "登船") }
                assertFalse(session.write(null, send))
                assertTrue(session.apply(state.current.messages.first(), send.toString()))
                assertFalse(state.current.generating)
                assertSame(session, state.tavern.session)
            }
            reopen(path) { state ->
                assertEquals("登船", state.current.messages.last().text)
                assertTrue(state.current.messages.last().fromUser)
                assertEquals("稍后再写", state.current.draft)
            }
        }
    }

    @Test
    fun scriptClickModifiesThisRequestAndAcceptsAnEmptyPatch() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup("""
                    replaceScriptButtons([{name:'甲板'}])
                    eventOnButton('甲板', async () => {
                        await createChatMessages([{role:'user', message:'登船'}])
                        await triggerSlash('/trigger')
                    })
                    eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
                        await Promise.resolve()
                        request.messages.push({role:'user', content:'观察海面'})
                    })
                """)
                state.connect()
                val chat = state.current
                val session = state.tavern.session!!
                assertEquals(listOf("甲板"), session.buttons["crew"])
                state.tavern.click(session, "crew", "甲板")
                state.gold(20)
                assertEquals("观察海面", client.turns.single().last { it.role == "user" }.text)
                assertEquals(PromptPurpose.Format, client.turns.single().last().purpose)
                assertEquals(listOf("登船"), chat.messages.filter { it.fromUser }.map { it.text })
                client.update = "<UpdateVariable><JSONPatch>[]</JSONPatch></UpdateVariable>"
                state.mvu.start(chat)
                state.gold(20)
                assertNull(chat.active.analysisError)
                assertEquals(client.update, chat.story?.update(chat.messages.last()))
                state.plugins.setScriptEnabled(chat, chat.role.tavernScripts.single(), false)
                state.tavern.refresh()
                assertTrue(state.tavern.session!!.buttons.isEmpty())
                state.tavern.click(session, "crew", "甲板")
                assertEquals(1, client.turns.size)
                state.mvu.start(chat)
                state.gold(20)
                assertNull(chat.active.analysisError)
            }
        }
    }

    @Test
    fun cancellingAutomaticAnalysisReleasesPendingSendAndDoesNotCommit() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup()
                state.connect()
                val chat = state.current
                state.mvu.storage.put("auto:${chat.preset.id}", "true")
                client.waitForResult = CompletableDeferred()
                chat.draft = "出发"
                chat.send(this)
                withTimeout(5000) { while (client.requests.isEmpty()) delay(5) }
                chat.draft = "继续"
                chat.send(this)
                assertEquals(1, client.turns.size)
                state.mvu.storage.put("auto:${chat.preset.id}", "false")
                chat.active.analysis!!.cancel()
                state.gold(20)
                assertEquals(2, client.turns.size)
                assertTrue(client.turns.last().any { "金币 20" in it.text })
            }
        }
    }

    @Test
    fun manualRetryPreviewUndoAndBranchReplay() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup()
                state.connect()
                val chat = state.current
                chat.draft = "保留草稿"
                val session = state.tavern.session!!
                assertTrue(session.apply(chat.messages.first(), """{"chat":{"港口":"南岸"},"send":"登船","trigger":true}"""))
                state.gold(20)
                assertEquals("保留草稿", chat.draft)
                assertTrue(client.requests.isEmpty())
                assertTrue(client.turns.single().any { "剧情专用" in it.text })
                assertFalse(client.turns.single().any { "更新专用" in it.text })
                val reply = chat.messages.last()
                repeat(2) {
                    state.mvu.start(chat)
                    state.gold(120)
                }
                assertTrue(client.requests.last().any { "更新专用" in it.text })
                assertFalse(client.requests.last().any { "剧情专用" in it.text })
                assertEquals(reply.text, chat.messages.last().text)
                assertTrue(chat.buildPrompt(input = "继续").any { "金币 120" in it.text })
                client.update = "<UpdateVariable>_.add('gold', -20);</UpdateVariable>"
                state.mvu.start(chat, correction = "实际奖励八十")
                state.gold(120)
                assertEquals(JsonPrimitive(100), chat.active.analysisPreview?.after?.get("gold"))
                state.mvu.confirm(chat)
                state.gold(100)
                state.mvu.undo(chat)
                state.gold(120)
                client.update = "<UpdateVariable>bad</UpdateVariable>"
                state.mvu.start(chat)
                state.gold(120)
                assertNotNull(chat.active.analysisError)
                val first = chat.active
                chat.regenerate(this, chat.messages.last())
                state.gold(20)
                chat.select(first)
                state.gold(120)
            }
            reopen(path, client) { state ->
                state.gold(120)
                assertEquals(4, client.requests.size)
            }
        }
    }

    @Test
    fun analysisSkipsHiddenHistoryAndDoesNotTargetHiddenReplies() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup()
                state.connect()
                val chat = state.current
                val hidden = TavernRow(null, buildJsonObject {
                    put("role", "assistant")
                    put("text", "幕后记录")
                    put("is_hidden", true)
                })
                assertTrue(chat.saveCardRows(chat.messages.size, listOf(hidden)) { _, _ -> null })
                state.mvu.start(chat)
                chat.active.analysis?.join()
                assertTrue(client.requests.isEmpty())
                state.mvu.storage.put("auto:${chat.preset.id}", "true")
                chat.draft = "登船"
                chat.send(this)
                state.gold(120)
                val parts = client.requests.single()
                assertTrue(parts.none { "幕后记录" in it.text })
                assertTrue(parts.any { "到达码头" in it.text })
                assertEquals("幕后记录", chat.messages[1].text)
            }
        }
    }

    @Test
    fun automaticAnalysisChecksConditionsAndDoesNotRunOnReopen() = withDatabase { path ->
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.setup()
                state.connect()
                val chat = state.current
                state.mvu.storage.put("auto:${chat.preset.id}", "true")
                val fast = state.library.configs.getValue("test").copy(id = "fast", modelId = "fast")
                state.configureModels(null, listOf(fast.item("") to fast), "test")
                state.selectTaskModel(TaskModel.Fast.slot, fast.id)
                state.mvu.storage.put("trigger:${chat.preset.id}", "银币")
                chat.draft = "第一轮"
                chat.send(this)
                state.gold(20)
                state.mvu.storage.put("trigger:${chat.preset.id}", "/金币/i")
                chat.draft = "第二轮"
                chat.send(this)
                state.gold(120)
                assertEquals(listOf("fast"), client.analysisModels)
            }
            reopen(path, client) { state ->
                state.gold(120)
                assertEquals(1, client.requests.size)
            }
        }
    }

    @Test
    fun firstValidResponseWinsAndCancelsOutstandingRequests() = runBlocking {
        for (strategy in RequestStrategy.entries) {
            var started = 0
            var stopped = 0
            val result = requestMvu(MvuOptions(strategy = strategy, attempts = 3)) {
                when (++started) {
                    1 -> throw ChatFailure("无效更新")
                    2 -> { delay(10); "生效" }
                    else -> try { awaitCancellation() } finally { stopped++ }
                }
            }
            assertEquals("生效", result)
            assertEquals(if (strategy == RequestStrategy.Serial) 0 else 1, stopped)
        }
    }
}
