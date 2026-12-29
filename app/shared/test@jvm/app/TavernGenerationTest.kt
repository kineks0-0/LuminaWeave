package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernRequests
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernWorker
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPrompts
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.Target
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import kotlin.test.*

class TavernGenerationTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "TAVERN_LOCAL_MODEL", matches = ".+")
    fun localModelStreamsThroughTheScriptButtonAndReturnsRawText() = withDatabase { path ->
        val script = """
            replaceScriptButtons([{name:'stream'}, {name:'raw'}])
            let chunks = ''
            eventOn(iframe_events.STREAM_TOKEN_RECEIVED_INCREMENTALLY, token => chunks += token)
            for (const name of ['stream', 'raw']) eventOnButton(name, async () => {
                try {
                    const user_input = 'Name two colors in English.'
                    const answer = name === 'stream'
                        ? await generate({user_input, should_stream:true, max_chat_history:0})
                        : await generateRaw({user_input, ordered_prompts:['chat_history','user_input'],
                            overrides:{chat_history:{prompts:[]}}, custom_api:{max_tokens:64}})
                    insertOrAssignVariables({[name]:answer, chunks})
                } catch (e) { insertOrAssignVariables({failure:e.message}) }
            })
        """
        val card = readCharacterCard("""{"name":"Guide","description":"Answer briefly.","first_mes":"Hello",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"guide","content":${JsonPrimitive(script)}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.panel = null
                val port = System.getenv("TAVERN_LOCAL_PORT")?.toInt() ?: 8080
                val model = ChatModel("local", "local", System.getenv("TAVERN_LOCAL_MODEL"), 4096, 64)
                state.configureModel(model.item(""), ChatService("local", "本地", "http://127.0.0.1:$port/v1", ""), model)
                state.tavern.refresh()
                val chat = state.current
                val before = chat.messages.map { it.id to it.text }
                for (name in listOf("stream", "raw")) {
                    state.tavern.click(assertNotNull(state.tavern.session), "guide", name)
                    withTimeout(60000) {
                        while (name !in chat.storyVariables && "failure" !in chat.storyVariables) delay(20)
                    }
                    assertNull(chat.storyVariables["failure"])
                    assertFalse(chat.storyVariables[name].isNullOrBlank())
                }
                assertEquals(chat.storyVariables["stream"], chat.storyVariables["chunks"])
                assertEquals(before, chat.messages.map { it.id to it.text })

                // 开局表单的 createChatMessages 和 /trigger 共用一次点击。
                val session = assertNotNull(state.tavern.session)
                assertTrue(session.apply(chat.messages.first(), """{"send":"Name a city.","trigger":true}"""))
                withTimeout(60000) {
                    while (chat.busy || chat.messages.size < before.size + 2) delay(20)
                }
                assertEquals(before.size + 2, chat.messages.size)
                assertEquals("Name a city.", chat.messages[before.size].text)
                assertTrue(chat.messages[before.size].fromUser)
                assertFalse(chat.messages.last().fromUser)
                assertTrue(chat.messages.last().text.isNotBlank())
            }
        }
    }

    private class Model : ChatClient {
        val started = CompletableDeferred<List<PromptPart>>()
        val release = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
            retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
            onReasoning: ((String) -> Unit)?): Int? {
            started.complete(parts)
            try {
                onReasoning?.invoke("风向")
                onText("白礁")
                release.await()
                onText("灯塔")
                return null
            } finally {
                ended.complete(Unit)
            }
        }
    }

    private fun scenario(check: suspend AppState.(Model) -> Unit) = withDatabase { path ->
        val script = """
            replaceScriptButtons([{name:'出航'}, {name:'停止'}])
            let log = []
            eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
                await Promise.resolve()
                const last = request.messages.at(-1)
                if (last.content === '航线') last.content += '图'
                if (last.content === '超长') last.content = '港'.repeat(20000)
                if (last.content === '移除') {
                    request.messages.pop()
                    request.messages.push({role:'user', content:'注入'})
                }
                if (last.content === '清空') last.content = ' '
                if (last.content === '复制') {
                    request.messages.unshift({...last, content:'注入'})
                    last.content = ''
                }
                if (last.content === '包装') request.messages[request.messages.length - 1] = {role:'user',content:'[包装]'}
                if (last.content === '重排') {
                    if (Object.keys(last).join() !== 'role,content') throw Error('消息字段变化')
                    request.messages.pop()
                    request.messages.unshift({...last, content:'改写'})
                    request.messages.push({role:'user', content:'注入'})
                }
                if (last.content === '重建') request.messages = JSON.parse(JSON.stringify(request.messages))
            })
            eventOn(iframe_events.STREAM_TOKEN_RECEIVED_FULLY, (text, id) => log.push(id + text))
            eventOnButton('出航', async () => {
                try {
                    injectPrompts([{id:'wind', content:'东风', role:'system', position:'in_chat', depth:2}])
                    const result = await generate({user_input:'航线', generation_id:'船',
                        should_stream:true, should_return_reasoning:true,
                        injects:[{position:'in_chat',depth:1,role:'system',content:'沿岸航行'}]})
                    insertOrAssignVariables({route:result.content, reason:result.reasoning, log:log.join('/')})
                } catch (e) { insertOrAssignVariables({failure:e.message}) }
            })
            eventOnButton('停止', () => stopGenerationById('船'))
            eventOn('auto_route', async () => {
                const answer = await generateRaw({user_input:'自动选项'})
                insertOrAssignVariables({auto:answer})
            })
        """
        val card = readCharacterCard("""{"name":"向导","description":"领航员","first_mes":"码头",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"port","content":${JsonPrimitive(script)}}]}}}
        """.encodeToByteArray())
        val client = Model()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.panel = null
                val model = ChatModel("test", "service", "test-model", 4096, 512)
                state.configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
                state.tavern.refresh()
                assertNull(state.tavern.error)
                withTimeout(6000) { state.check(client) }
            }
        }
    }

    @Test
    fun removedTurnKeepsDraftAndNeverRestoresFilteredText() = scenario { model ->
        coroutineScope {
            val before = current.messages.toList()
            suspend fun blocked(text: String, reason: String) {
                current.draft = text
                current.send(this@coroutineScope)
                while (current.busy) yield()
                assertContains(current.notice.orEmpty(), reason)
                assertEquals(text, current.draft)
                assertEquals(before, current.messages)
                assertFalse(model.started.isCompleted)
            }
            blocked("移除", "角色卡脚本")
            blocked("清空", "角色卡脚本")
            blocked("复制", "角色卡脚本")
            library.globalScripts = listOf(RegexScript(find = "隐藏", targets = listOf(Target.User.code), promptOnly = true))
            blocked("隐藏", "过滤")
            current.draft = "隐藏航线"
            current.send(this)
            val parts = model.started.await()
            model.release.complete(Unit)
            assertEquals("航线", parts.single { it.purpose == PromptPurpose.Turn }.text)
            assertTrue(parts.none { "隐藏" in it.text })
        }
    }

    @Test
    fun scriptReorderingKeepsTurnAndHistorySourcesWithoutDuplicatingTags() = scenario {
        val history = PromptPart("assistant", "码头", "消息 1", purpose = PromptPurpose.History)
        val turn = PromptPart("user", "重排", "本轮输入", purpose = PromptPurpose.Turn)
        val parts = tavern.prepareRequest(current, current.active, listOf(history, turn))
        assertEquals(listOf(turn.copy(text = "改写"), history, PromptPart("user", "注入", "角色卡脚本")), parts)
        assertEquals(listOf("改写", "<对话历史>", "码头", "</对话历史>", "注入"), parts.modelMessages().map { it.text })
        val rebuilt = listOf(history, turn.copy(text = "重建"))
        assertEquals(rebuilt, tavern.prepareRequest(current, current.active, rebuilt))
        val wrapped = tavern.prepareRequest(current, current.active, listOf(history, turn.copy(text = "包装")))
        assertEquals(listOf(history, turn.copy(text = "[包装]")), wrapped)
    }

    @Test
    fun concurrentButtonsResumeInTheirOwnScript() = runBlocking {
        val worker = TavernWorker("并发生成")
        val code = """
            eventOnButton('问路', async () => {
                const answer = await generateRaw({generation_id:'same', user_input:'问路'})
                insertOrAssignVariables({[getScriptId()]: answer})
            })
        """
        try {
            worker.start(readTavernFrontend(), listOf("a", "b").map { TavernScript(it, it, code, true) },
                """{"hostApi":2,"variables":{},"messages":[]}""")
            worker.click("script_button_a:问路")
            worker.click("script_button_b:问路")
            assertEquals(2, worker.drain().size)
            for ((id, key) in listOf(1 to "a", 2 to "b")) {
                worker.reply(Json.parseToJsonElement("""{"id":$id,"result":{"content":"$key"}}""").jsonObject)
                assertEquals(JsonPrimitive(key), worker.drain().single().getValue("chat").jsonObject[key])
            }
        } finally {
            worker.close()
        }
    }

    @Test
    fun clickResumesAfterStreamingWithoutAddingChatMessages() = scenario { model ->
        val before = current.messages.toList()
        current.draft = "草稿"
        tavern.click(tavern.session!!, "port", "出航")
        val parts = model.started.await()
        assertEquals("航线图", parts.last().text)
        assertEquals(1, parts.count { it.text == "东风" })
        assertEquals("沿岸航行", parts[parts.lastIndex - 1].text)
        assertTrue(parts.any { "领航员" in it.text })
        tavern.refresh()
        model.release.complete(Unit)
        while ("route" !in current.storyVariables) delay(5)
        assertEquals("白礁灯塔", current.storyVariables["route"])
        assertEquals("风向", current.storyVariables["reason"])
        assertEquals("船白礁/船白礁灯塔", current.storyVariables["log"])
        assertEquals(before.map { it.text }, current.messages.map { it.text })
        assertEquals("草稿", current.draft)
    }

    @Test
    fun authorizedEventCanGenerateWithoutClicking() = scenario { model ->
        current.active.tavernEvent("auto_route")
        assertEquals("自动选项", model.started.await().last().text)
        model.release.complete(Unit)
        while (current.storyVariables["auto"] == null) delay(10)
        assertEquals("白礁灯塔", current.storyVariables["auto"])
    }

    @Test
    fun secondClickCanCancelSuspendedButton() = scenario { model ->
        tavern.click(tavern.session!!, "port", "出航")
        model.started.await()
        tavern.click(tavern.session!!, "port", "停止")
        model.ended.await()
        assertEquals("生成已停止", current.storyVariables["failure"])
        assertNull(current.storyVariables["route"])
    }

    @Test
    fun revokingCardPermissionCancelsAutomaticRequest() = scenario { model ->
        current.active.tavernEvent("auto_route")
        model.started.await()
        plugins.allowCardScripts(current.role.id, false)
        tavern.refresh()
        model.ended.await()
        assertTrue(tavern.session!!.scripts.isEmpty())
        assertNull(current.storyVariables["auto"])
    }

    @Test
    fun switchingSessionCancelsPendingModel() = scenario { model ->
        tavern.click(tavern.session!!, "port", "出航")
        model.started.await()
        val original = current
        open(chats.first { it !== original })
        assertNotSame(original, current)
        tavern.refresh()
        model.ended.await()
        assertNull(current.storyVariables["route"])
    }

    @Test
    fun overridesAreRequestScopedAndCannotRedirectTheModel() = scenario { model ->
        val params = Json.parseToJsonElement("""{"user_input":"出发","overrides":{
            "char_description":"船长","persona_description":"水手","world_info_before":"北港","world_info_after":"东港",
            "chat_history":{"author_note":"晴天","prompts":[{"role":"assistant","content":"早安"}]}},
            "ordered_prompts":["world_info_before","char_description","world_info_after","chat_history","user_input"]}""").jsonObject
        val plan = current.promptPlan()
        val raw = plan.tavernPrompts("generateRaw", params)
        assertEquals(listOf("北港", "船长", "东港", "晴天", "早安", "出发"), raw.map { it.text })
        assertEquals("assistant", raw[4].role)
        val regular = plan.tavernPrompts("generate", JsonObject(params - "ordered_prompts")).joinToString { it.text }
        assertTrue("船长" in regular && "水手" in regular && "早安" in regular && "领航员" !in regular && "码头" !in regular)
        assertTrue(plan.tavernPrompts("generate", JsonObject(emptyMap())).any { "领航员" in it.text })
        coroutineScope {
            val replies = mutableListOf<JsonObject>()
            val page = TavernRequests(tavern.session!!, this, current.messages.first()) { replies.add(it) }
            page.accept(Json.parseToJsonElement("""[{"id":1,"method":"generate","params":{
                "custom_api":{"apiurl":"https://elsewhere.invalid/v1"}}}]""").jsonArray, true)
            while (page.running) yield()
            assertTrue("error" in replies.single())
            assertFalse(model.started.isCompleted)
            page.accept(Json.parseToJsonElement("""[{"id":2,"method":"generateRaw","params":{
                "ordered_prompts":["user_input"],"user_input":"超长"}}]""").jsonArray, true)
            while (page.running) yield()
            assertEquals(JsonPrimitive("超出模型输入预算"), replies.last()["error"])
            assertFalse(model.started.isCompleted)
        }
    }

    @Test
    fun rawUsesOnlyOrderedPromptsAndRejectsBackgroundRequests() = scenario { model ->
        val params = Json.parseToJsonElement("""{"user_input":"海图","max_chat_history":0,
            "ordered_prompts":[{"role":"system","content":"说明"},"chat_history","user_input"]}""").jsonObject
        val parts = current.promptPlan(input = "海图").tavernPrompts("generateRaw", params)
        assertEquals(listOf("说明", "海图"), parts.map { it.text })
        val implicit = Json.parseToJsonElement("""{"user_input":"海图","ordered_prompts":[{"role":"system","content":"说明"}]}""")
        assertEquals(parts, current.promptPlan().tavernPrompts("generateRaw", implicit.jsonObject))
        coroutineScope {
            val replies = mutableListOf<JsonObject>()
            val page = TavernRequests(tavern.session!!, this, current.messages.first()) { replies.add(it) }
            val request = Json.parseToJsonElement("""[{"id":1,"method":"generateRaw","params":$params}]""").jsonArray
            page.accept(request, false)
            while (page.running) yield()
            assertTrue("error" in replies.single())
            assertFalse(model.started.isCompleted)
            page.accept(request, true)
            assertEquals(parts, model.started.await())
            model.release.complete(Unit)
            while (page.running) yield()
            assertEquals("白礁灯塔", replies.last().getValue("result").jsonObject["content"]?.jsonPrimitive?.content)
        }
    }
}
