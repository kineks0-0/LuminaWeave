package io.github.kineks0_0.luminaweave.app.chat

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.enableBuiltIn
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.character.*
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class AgentTest {
    private val service = ChatService("s", "本地", "http://localhost", "")
    private val model = ChatModel("chat", "s", "chat", 8192, 512)
    private val fast = model.copy(id = "fast", modelId = "fast")
    private val calls = mutableListOf<AgentRequest>()
    private val sent = mutableListOf<List<PromptPart>>()
    private val models = mutableListOf<String>()
    private var answer: suspend (AgentRequest) -> String = { "{}" }
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): AgentReply {
            calls.add(request)
            models.add(model.id)
            val reply = Json.parseToJsonElement(answer(request))
            return AgentReply((reply as? JsonArray ?: listOf(reply)).mapIndexed { index, args ->
                AgentCall(request.tool.name, args.jsonObject, "call$index")
            })
        }

        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            sent.add(parts)
            onSent()
            if (parts.any { "lw-plugin" in it.text }) onText(
                """<lw-reply>好，明天改去钟楼。</lw-reply><lw-plugin id="luminaweave.memory">{"operations":[]}</lw-plugin>"""
            ) else onText("好")
            return null
        }
    }

    private suspend fun AppState.prepare(): Conversation {
        open(chats.first { it.title == "东岸来信" })
        configureModels(service, listOf(model, fast).map { it.item("") to it }, model.id)
        selectTaskModel(TaskModel.Fast.slot, fast.id)
        plugins.native.storage(LongTermMemory.id).put("judge:${current.preset.id}", "false")
        plugins.setAgentOverride(current, true)
        return current
    }

    private suspend fun until(done: () -> Boolean) = withTimeout(6000) { while (!done()) delay(10) }

    private fun withChat(block: suspend CoroutineScope.(AppState, Conversation) -> Unit) = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state -> block(state, state.prepare()) }
        }
    }

    @Test fun reviewUsesCurrentBookAccessAndRoutesResultsByCall() = withChat { state, chat ->
        state.saveBook(WorldBook("b", "两地", listOf(
            WorldEntry("码头", "八点关门", listOf("东岸码头")),
            WorldEntry("钟楼", "九点开门", listOf("南城钟楼"))
        )), global = true)
        state.saveBook(WorldBook("hidden", "临时", listOf(WorldEntry("密道", "暗门位置", listOf("东岸码头")))), global = true)
        answer = { request ->
            if (request.previous.isEmpty()) {
                state.updateChatBooks(ChatBooks().setEnabled("hidden", false))
                """[{"books":["东岸码头","码头"]},{"books":["南城钟楼"],"review":true}]"""
            } else "{}"
        }
        chat.draft = "今晚见"
        chat.send(this)
        until { !chat.busy }
        assertEquals(2, calls.size)
        val outputs = calls.last().previous.associate { it.call.id to it.output.getValue("books").jsonArray.map { row -> row.jsonPrimitive.content } }
        assertEquals(mapOf("call0" to listOf("八点关门"), "call1" to listOf("九点开门")), outputs)
        assertTrue(sent.single().none { "暗门位置" in it.text })
    }

    @Test fun revokedBooksStayOutOfJsonRetry() = withChat { state, chat ->
        state.saveBook(WorldBook("b", "夜", listOf(WorldEntry("灯", "夜间亮灯", listOf("码头")))), global = true)
        answer = { request ->
            when {
                request.previous.isEmpty() -> """{"books":["码头"],"review":true}"""
                request.native -> {
                    state.allowAgentBooks(false)
                    throw ToolsUnsupported()
                }
                else -> "{}"
            }
        }
        chat.draft = "到了"
        chat.send(this)
        until { !chat.busy }
        assertEquals(listOf(true, true, false), calls.map { it.native })
        assertContains(calls[1].previous.single().output.toString(), "夜间亮灯")
        assertTrue(calls[2].previous.single().output.getValue("books").jsonArray.isEmpty())
        assertTrue(sent.single().none { "夜间亮灯" in it.text })
    }

    @Test fun forgottenMemoryStaysOutOfRetryWhenAnotherFactContainsItsText() = withChat { state, chat ->
        state.plugins.enableBuiltIn("memory")
        val host = state.plugins.native
        host.select(chat.id, LongTermMemory.id)
        val log = host.log(chat)
        val path = chat.messages.toList()
        log.append(path, listOf(Change(null, "老地方"), Change(null, "老地方在东岸码头")))
        val forgotten = log.at(path).first { it.content == "老地方" }
        answer = { request ->
            when {
                request.previous.isEmpty() -> """{"memory":["老地方"],"review":true}"""
                request.native -> {
                    log.append(path, listOf(Change(forgotten.id, null)))
                    throw ToolsUnsupported()
                }
                else -> "{}"
            }
        }
        chat.draft = "今晚见"
        chat.send(this)
        until { !chat.busy }
        fun results(index: Int) = calls[index].previous.single().output.getValue("memory").jsonArray.map { it.jsonPrimitive.content }
        assertContains(results(1), "老地方")
        assertEquals(listOf("老地方在东岸码头"), results(2))
    }

    @Test fun oversizedLookupKeepsOrdinaryHitsAndShortSupplements() = withChat { state, chat ->
        state.saveBook(WorldBook("b", "夜", listOf(
            WorldEntry("码头", "大段设定".repeat(3000), listOf("港口")),
            WorldEntry("码头", "夜间亮灯", listOf("港口")),
            WorldEntry("码头", "带上船票", listOf("今晚"))
        )), global = true)
        answer = { """{"books":["码头"]}""" }
        chat.draft = "今晚见"
        chat.send(this)
        until { !chat.busy }
        val prompt = sent.single().joinToString { it.text }
        assertContains(prompt, "带上船票")
        assertContains(prompt, "夜间亮灯")
        assertFalse("大段设定" in prompt)
        assertEquals(1, calls.size)
        assertNull(chat.notice)
    }

    @Test fun branchRecallReviewAndFinalReply() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                state.plugins.enableBuiltIn("memory")
                val host = state.plugins.native
                host.select(chat.id, LongTermMemory.id)
                val place = "老地方在东岸码头"
                host.log(chat).append(chat.messages, listOf(Change(null, place)))
                assertTrue(host.lookup(chat, chat.active, chat.messages.dropLast(1), setOf("老地方")).isEmpty())
                val entry = WorldEntry("夜间规定", "夜间封闭", listOf("东岸码头"))
                state.saveBook(WorldBook("port", "港口", listOf(entry)), global = true)
                answer = {
                    if (it.previous.isEmpty())
                        """{"memory":["老地方"],"reminder":"是否同意改约","review":true}"""
                    else """{"books":["东岸码头"],"review":true}"""
                }
                chat.draft = "今晚还是老地方，明天起改去钟楼，好吗？"
                assertFalse(chat.preview.parts.any { "夜间封闭" in it.text })
                assertTrue(calls.isEmpty())
                chat.send(this)
                until { !chat.busy }
                assertEquals(listOf("fast", "fast"), models)
                assertContains(calls.last().previous.single().output.toString(), place)
                val prompt = sent.single().joinToString { it.text }
                assertContains(prompt, "夜间封闭")
                assertContains(prompt, "是否同意改约")
                assertEquals(1, Regex(place).findAll(prompt).count())
                assertEquals(listOf(place), host.log(chat).at(chat.messages).map { it.content })
                assertFalse(chat.preview.parts.any { "是否同意改约" in it.text })
                host.select(chat.id, "off")
                assertTrue(host.lookup(chat, chat.active, chat.messages, setOf("老地方")).isEmpty())
            }
        }
    }

    @Test fun failuresContinueButStopKeepsDraft() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                answer = { throw ChatFailure("服务超时") }
                chat.draft = "你好"
                chat.send(this)
                until { !chat.busy }
                assertEquals(1, sent.size)
                assertEquals(1, calls.size)
                state.saveBook(WorldBook("b", "夜", listOf(WorldEntry("灯", "夜间亮灯", listOf("码头")))), global = true)
                answer = {
                    if (it.previous.isNotEmpty()) throw ChatFailure("复查超时")
                    """{"books":["码头"],"review":true}"""
                }
                chat.draft = "到了"
                chat.send(this)
                until { !chat.busy }
                assertEquals(2, sent.size)
                assertTrue(sent.last().any { "夜间亮灯" in it.text })
                answer = { awaitCancellation() }
                chat.draft = "保留这条"
                chat.send(this)
                until { chat.assisting }
                chat.stop()
                until { !chat.busy }
                assertEquals("保留这条", chat.draft)
                assertEquals(2, sent.size)
            }
        }
    }

    @Test fun presetAndModelChoicesSurviveRestart() = withDatabase { path ->
        reopen(path, client) { state ->
            val chat = state.prepare()
            state.selectTaskModel(TaskModel.ChatAgent.slot, model.id)
            state.selectTaskModel(TaskModel.CardAgent.slot, fast.id)
            state.updatePreset(PromptPreset.Standard, PromptPreset.Standard.defaults.copy(chatAgent = true))
            state.selectPreset(PromptPreset.Light)
            assertTrue(chat.chatAgent)
            state.plugins.setAgentOverride(chat, false)
            state.selectPreset(PromptPreset.Standard)
            assertFalse(chat.chatAgent)
            state.allowAgentBooks(false)
            state.saveBook(WorldBook("no", "禁用", listOf(WorldEntry("店", "禁查", listOf("店"),
                rules = EntryRules(allowAgent = false)))))
        }
        reopen(path, client) { state ->
            assertFalse(state.library.allowAgentBooks)
            assertFalse(state.library.worldBooks.getValue("no").entries.single().rules.allowAgent)
            assertEquals(model.id, state.library.models[TaskModel.ChatAgent.slot])
            assertEquals(fast.id, state.library.models[TaskModel.CardAgent.slot])
            assertFalse(state.current.chatAgent)
            state.plugins.setAgentOverride(state.current, null)
            assertTrue(state.current.chatAgent)
            state.selectPreset(PromptPreset.Light)
            assertFalse(state.current.chatAgent)
        }
    }

    @Test fun worldBookRestrictionsAndDeduplication() {
        val base = WorldEntry("码头", "夜间封闭", listOf("港口"))
        val book = WorldBook("b", "港口", listOf(
            base, base.copy(text = "禁用", enabled = false),
            base.copy(text = "不授权", rules = EntryRules(allowAgent = false)),
            base.copy(text = "零深度", scanDepth = 0), base.copy(text = "需密令", secondaryKeys = listOf("密令")),
            base.copy(text = "条件", rules = EntryRules(aiCondition = "已抵达")),
            base.copy(text = "排除", secondaryKeys = listOf("今晚"), condition = KeyCondition.NoneOf)
        ))
        val collected = mutableListOf<String>()
        val input = PromptInput(turn = "今晚", books = listOf(book),
            scan = ScanOptions(agentQueries = setOf("码头"), agentResults = mapOf("码头" to collected)))
        assertEquals(listOf("夜间封闭"), ChatComponents.worldBooks.evaluate(input).parts.map { it.text })
        assertEquals(listOf("夜间封闭"), collected)
        val ordinary = ChatComponents.worldBooks.evaluate(input.copy(turn = "今晚去港口"))
        assertEquals(1, ordinary.parts.count { it.text == "夜间封闭" })
        assertTrue(ordinary.parts.any { it.text == "不授权" })
        assertTrue(collected.all { it == "夜间封闭" })
    }

    @Test fun cardRetriesShareOneRequestAndOnlyUnsupportedToolsAreRemembered() = withChat { state, _ ->
        val role = Role("one", "渡船人", personality = "开朗")
        val draft = CardDialogue(changes = mapOf(CardField.Opening to "你好"))
        suspend fun send() = state.askCard(draft, role, true, "改性格")
        val valid = """{"changes":{"personality":"沉稳"}}"""
        for (invalid in listOf("[]", "[{},{}]", """{"changes":{"scripts":"脚本"}}""",
            """{"changes":{"name":" "}}""", """{"question":"如何？","changes":{"bio":"旅人"}}""")) {
            calls.clear()
            answer = { if (it.native) invalid else valid }
            val result = send()
            assertEquals(listOf(true, false), calls.map { it.native })
            assertEquals(calls.first().context, calls.last().context)
            assertEquals("改性格", result.turns.single().user)
            assertEquals(draft.changes + (CardField.Personality to "沉稳"), result.changes)
        }
        assertTrue(service.jsonOnlyModels.isEmpty())
        calls.clear()
        answer = { if (it.native) throw ToolsUnsupported() else """{"changes":{}}""" }
        assertFailsWith<ChatFailure> { send() }
        assertEquals(listOf(true, false), calls.map { it.native })
        calls.clear()
        answer = { if (calls.size == 1) "{}" else valid }
        assertEquals("沉稳", send().changes[CardField.Personality])
        assertEquals(listOf(false, false), calls.map { it.native })
        calls.clear()
        answer = { throw ChatFailure("服务超时") }
        assertFailsWith<ChatFailure> { send() }
        assertEquals(1, calls.size)
    }

    @Test fun cardDraftAndSelectedEdits() = withDatabase { path ->
        val role = Role("actor", "渡船人", openings = listOf("请上船", "你好"), defaultOpening = 1,
            personality = "热情", originalJson = """{"custom":"keep"}""")
        reopen(path, client) { state ->
            state.prepare()
            state.selectTaskModel(TaskModel.CardAgent.slot, model.id)
            val draft = CharacterDraft(role)
            assertTrue(state.saveCharacter(draft, false))
            state.editCharacter(role)
            answer = { """{"question":"希望他有什么性格？"}""" }
            val first = state.askCard(CardDialogue(), role, true, "修改角色")
            assertTrue(first.changes.isEmpty())
            answer = { """{"changes":{"personality":"沉稳","opening":"又见面了"}}""" }
            val second = state.askCard(first, role, true, "沉稳一点，改下开场白")
            assertContains(calls.last().context.toString(), "希望他有什么性格")
            assertFalse("custom" in calls.last().context.toString())
            assertEquals(role, state.characterDraft?.role)
            assertEquals(draft, second.applyTo(draft, emptySet()))
            val opening = second.applyTo(draft, setOf(CardField.Opening))
            assertEquals(listOf("请上船", "又见面了"), opening.role.openings)
            assertNotEquals(1, opening.versioned(role, setOf(1)).openingIds[1])
            answer = { """{"changes":{"opening":"你好"}}""" }
            val revised = state.askCard(second, role, true, "开场白恢复原文")
            val context = calls.last().context
            assertEquals("你好", context.getValue("原文").jsonObject.getValue("opening").jsonPrimitive.content)
            assertEquals("又见面了", context.getValue("当前草稿").jsonObject.getValue("opening").jsonPrimitive.content)
            assertEquals(mapOf(CardField.Personality to "沉稳"), revised.changes)
            assertFalse("custom" in context.toString())
            assertTrue(state.saveCharacter(second.applyTo(draft, setOf(CardField.Personality)), false))
            answer = { """{"changes":{"scripts":"拒绝"}}""" }
            assertFailsWith<ChatFailure> { state.askCard(second, role, true, "改脚本") }
            answer = { """{"changes":{"name":"钟表匠","bio":"住在钟楼"}}""" }
            val blank = CharacterDraft()
            val new = state.askCard(CardDialogue(), blank.role, false, "写一个钟表匠")
            val made = new.applyTo(blank, new.changes.keys)
            assertTrue(state.saveCharacter(made.withOpening("手动添加"), false))
            assertTrue(models.all { it == model.id })
        }
        reopen(path, client) { state ->
            val saved = state.library.role(role.id)
            assertEquals("沉稳", saved.personality)
            assertEquals(role.openings, saved.openings)
            assertEquals(role.originalJson, saved.originalJson)
            assertEquals("手动添加", state.library.roles.single { it.title == "钟表匠" }.opening)
        }
    }
}
