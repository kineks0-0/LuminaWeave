package io.github.kineks0_0.luminaweave.app.state

import androidx.lifecycle.viewModelScope
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.memory.batchKey
import io.github.kineks0_0.luminaweave.app.plugins.memory.checkedIndices
import io.github.kineks0_0.luminaweave.app.plugins.memory.markChecked
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.chat.HistoryStart
import io.github.kineks0_0.luminaweave.domain.chat.MessageEdited
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.chat.firstLineTitle
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.tavernPageOwner
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withVariableCommands
import io.github.kineks0_0.luminaweave.domain.chat.MemorySource
import io.github.kineks0_0.luminaweave.domain.chat.StoppedReply
import io.github.kineks0_0.luminaweave.domain.summary.SummaryKind
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.*
import kotlinx.coroutines.*

class AppStateTest {
    @Test
    fun freshInstallAndRestartKeepOnlyAnEmptyAssistant() = withEmptyDatabase { path ->
        fun checkState(state: AppState) {
            val chat = state.chats.single()
            assertEquals(Role.Assistant, chat.role)
            assertTrue(chat.messages.isEmpty())
            assertEquals(listOf(Role.Assistant), state.library.roles.toList())
            assertEquals(listOf(Kind.Character), state.library.items.map { it.kind })
            assertTrue(state.library.profiles.isEmpty())
            assertTrue(state.library.books.isEmpty())
            assertTrue(state.library.pinned.isEmpty())
            assertFalse(state.modelReady)
        }
        checkState(AppState(false))
        repeat(2) { reopen(path) { checkState(it) } }
    }

    @Test
    fun configurationKeepsUnsentInput() {
        val state = AppState(false)
        state.current.draft = "帮我写一封信"
        state.submit()
        assertEquals(Panel.Model, state.panel)
        assertEquals("帮我写一封信", state.current.draft)
        assertTrue(state.current.messages.isEmpty())
    }

    @Test
    fun stoppingKeepsPartialReplyAndNextDraft() = runBlocking {
        val state = sampleState()
        val chat = state.current
        chat.draft = "帮我写一封信"
        chat.send(this)
        awaitReply(chat)
        chat.draft = "语气再轻松一点"
        chat.send(this)
        val received = chat.messages.last().text
        state.open(state.chats.last())
        assertTrue(state.current.draft.isEmpty())
        state.open(chat)
        chat.stop()
        yield()
        assertFalse(chat.generating)
        assertEquals(2, chat.messages.size)
        assertTrue(received.isNotEmpty())
        assertEquals(received, chat.messages.last().text)
        assertEquals("语气再轻松一点", chat.draft)
    }

    @Test
    fun startingAnotherChatDoesNotOverwriteHistory() = runBlocking {
        val state = sampleState()
        val previous = state.chats.first { it.role == Role.Lan }
        val size = state.chats.size
        state.start(Role.Lan)
        assertEquals(size + 1, state.chats.size)
        assertSame(state.current, state.chats.first())
        assertEquals(Role.Lan.opening, state.current.messages.single().text)
        assertEquals(2, previous.messages.size)
        state.open(previous)
        assertSame(previous, state.current)
        assertEquals(size + 1, state.chats.size)
    }

    private suspend fun awaitReply(chat: Conversation) = withTimeout(3000) {
        while (chat.generatingBranch?.awaitingFirstChunk == true) delay(10)
    }

    private val harborCard = """{
        "spec":"chara_card_v3","data":{"name":"阿岚","description":"信使","personality":"冷漠",
        "first_mes":"码头见","alternate_greetings":["钟楼见"],"extensions":{"custom":{"tag":1}},
        "system_prompt":"隐藏指令","post_history_instructions":"隐藏后缀",
        "character_book":{"name":"港城设定","entries":[{"comment":"东岸渡口","keys":["码头"],"content":"夜间开放"}]}}
    }"""

    @Test
    fun saveAsKeepsOriginalCardAndUsesChosenOpeningAfterRestart() = withDatabase { path ->
        val draft = readCharacterCard(harborCard.encodeToByteArray())
        val book = assertNotNull(draft.book)
        val id = draft.role.id
        reopen(path) { state ->
            val library = state.library
            val size = state.chats.size
            assertFalse(state.saveCharacter(draft, startChat = true))
            val roleName = library.suggestName(Kind.Character, draft.role.title)
            val bookName = library.suggestName(Kind.Book, book.title)
            assertEquals("阿岚（2）", roleName)
            assertEquals("港城设定（2）", bookName)
            val edited = draft.copy(
                role = draft.role.copy(title = roleName, defaultOpening = 1, personality = "热情"),
                bundledBook = book.copy(title = bookName), linkedBooks = listOf("guild")
            ).withOpening("{{user}}，我是{{char}}。灯塔见。")
            assertTrue(state.saveCharacter(edited, startChat = false))
            assertEquals(size, state.chats.size)
            assertEquals(Role.Lan, library.role(Role.Lan.id))
            assertTrue(Role.Lan to "port" in library.books)
        }
        reopen(path) { state ->
            val role = state.library.role(id)
            assertEquals(listOf(book.id, "guild"), state.library.books.filter { it.first == role }.map { it.second })
            assertEquals("码头见", role.openings.first())
            state.start(role)
            assertEquals("小雨，我是阿岚（2）。灯塔见。", state.current.messages.single().text)
            assertTrue(state.current.buildPrompt().none { it.text == "夜间开放" })
            val parts = state.current.buildPrompt(input = "我们去码头吧")
            assertEquals(1, parts.count { it.text == "我们去码头吧" })
            assertEquals("世界书（角色） · 港城设定（2） · 东岸渡口", parts.single { it.text == "夜间开放" }.source)
            assertContains(parts.first().text, "热情")
            assertTrue(parts.none { "隐藏" in it.text || "冷漠" in it.text })
            state.editCharacter(role)
            val edit = assertNotNull(state.characterDraft)
            assertTrue(state.saveCharacter(edit.copy(role = role.copy(bio = "领航员")).withOpening("明天见"), false))
            assertContains(state.current.buildPrompt().first().text, "领航员")
        }
        reopen(path) { state ->
            assertEquals(harborCard, state.current.role.originalJson)
            assertEquals("明天见", state.current.role.opening)
            assertEquals("小雨，我是阿岚（2）。灯塔见。", state.current.messages.single().text)
            state.current.draft = "出发"
            coroutineScope { state.current.send(this) }
            assertTrue(state.delete(state.current.role.item, Role.Nan.item))
        }
        reopen(path) { state ->
            assertEquals(Role.Nan, state.current.role)
            assertNull(state.library.name(id))
            assertEquals(book.copy(title = "港城设定（2）"), state.library.worldBooks[book.id])
            assertEquals(-1, state.current.active.opening)
            state.current.selectOpening(0)
            assertEquals(Role.Nan.opening, state.current.messages.single().text)
            state.current.selectOpening(-1)
            assertEquals("小雨，我是阿岚（2）。灯塔见。", state.current.messages.first().text)
        }
    }

    @Test
    fun skippingBundledBookPreservesOnlyTheRawCard() = withDatabase { path ->
        val draft = readCharacterCard(harborCard.encodeToByteArray())
        reopen(path) { state ->
            val card = draft.copy(role = draft.role.copy(title = "新信使"), includeBook = false)
            assertTrue(state.saveCharacter(card, startChat = true))
        }
        reopen(path) { state ->
            assertEquals(harborCard, state.current.role.originalJson)
            assertEquals("码头见", state.current.messages.single().text)
            assertTrue(state.library.worldBooks.isEmpty())
            assertTrue(state.library.books.none { it.first.id == draft.role.id })
            assertTrue(state.current.buildPrompt().none { it.text == "夜间开放" })
        }
    }

    @Test
    fun nameOnlyCharacterStartsEmptyAndEditsReachEveryChat() = withDatabase { path ->
        val role = Role("sailor", "水手")
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role), startChat = true))
            assertTrue(state.current.messages.isEmpty())
            state.current.draft = "你好"
            coroutineScope { state.current.send(this) }
            state.start(role)
            state.togglePin(role)
            assertTrue(state.saveCharacter(CharacterDraft(role.copy(personality = "热情")), false))
            val chats = state.chats.filter { it.role.id == role.id }
            assertEquals(2, chats.size)
            for (chat in chats) assertContains(chat.buildPrompt().first().text, "热情")
        }
        reopen(path) { state ->
            assertEquals(state.current.role, state.library.pinned.last())
            assertTrue(state.current.messages.isEmpty())
            assertContains(state.current.buildPrompt().first().text, "热情")
        }
    }

    @Test
    fun deletingPersonaReplacesEveryReferenceButKeepsOtherBranches() = withDatabase { path ->
        reopen(path) { state ->
            val data = state.library
            val boat = data.items.single { it.id == "boat" }
            val ink = data.items.single { it.id == "ink" }
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            chat.select(chat.branches[1])
            state.selectPersona(boat)
            chat.draft = "林舟"
            assertFalse(state.delete(boat))
            assertFalse(state.delete(boat, boat))
            assertFalse(state.delete(boat, Role.Lan.item))
            assertEquals("boat", data.persona(chat))
            assertTrue(state.delete(boat, ink))
            assertEquals("ink", data.persona(chat))
            assertFalse(boat in data.items)
            chat.select(chat.branches.first())
            assertEquals("rain", data.persona(chat))
            assertEquals("rain", data.defaultPersona)
            assertTrue(state.savePersona(Persona(name = "海风")))
            val breeze = data.items.single { it.title == "海风" }
            assertTrue(state.delete(data.items.single { it.id == "rain" }, breeze))
        }
        reopen(path) { state ->
            val data = state.library
            assertEquals("海风", data.name(data.defaultPersona))
            assertEquals("海风", data.name(data.persona(state.current)))
            assertTrue(data.items.none { it.id == "boat" || it.id == "rain" })
            assertTrue(data.personas.values.none { it == "boat" || it == "rain" })
            state.current.select(state.current.branches[1])
            assertEquals("ink", data.persona(state.current))
            assertEquals("林舟", state.current.draft)
            state.start(Role.Nan)
            assertEquals("海风", data.name(data.persona(state.current)))
        }
    }

    @Test
    fun replacingSharedRolePreservesMessagesAndOtherBookLinks() = withDatabase { path ->
        reopen(path) { state ->
            val data = state.library
            state.filter = Role.Lan
            assertFalse(state.delete(Role.Lan.item))
            assertTrue(state.delete(Role.Lan.item, Role.Yuan.item))
            assertNull(state.filter)
            assertEquals(listOf("南星"), data.impact(data.items.single { it.id == "port" }, state.chats))
        }
        reopen(path) { state ->
            assertFalse(Role.Lan in state.library.roles)
            assertEquals(3, state.chats.count { it.role == Role.Yuan })
            state.open(state.chats.first { it.title == "末班渡船" })
            assertEquals("船缓缓离了岸。", state.current.messages.last().text)
            assertEquals(2, state.chats.first { it.title == "东岸来信" }.branches.size)
            assertTrue(state.library.items.any { it.id == "guild" })
            assertEquals(listOf(Role.Nan to "port"), state.library.books.toList())
        }
    }

    @Test
    fun deletingSharedBookAndModelUnlinksWithoutSendingTheDraft() = withDatabase { path ->
        reopen(path) { state ->
            val data = state.library
            state.configureModel()
            state.start(Role.Nan)
            state.current.draft = "下一句"
            val book = data.items.first { it.id == "port" }
            assertEquals(setOf("阿岚", "南星"), data.impact(book, state.chats).toSet())
            assertTrue(state.delete(book))
            assertEquals(3, data.impact(demoModel, state.chats).size)
            assertTrue(state.delete(demoModel))
        }
        reopen(path) { state ->
            assertEquals(listOf(Role.Lan to "guild"), state.library.books.toList())
            assertTrue(state.library.items.none { it.id == "port" || it == demoModel })
            assertTrue(state.library.models.isEmpty())
            assertFalse(state.modelReady)
            state.submit()
            assertEquals(Panel.Model, state.panel)
            assertEquals("下一句", state.current.draft)
            assertEquals(1, state.current.messages.size)
            state.configureModel()
            state.open(state.chats.first { it.role == Role.Assistant && it.title == Role.Assistant.title })
            assertFalse(state.modelReady)
        }
    }

    @Test
    fun draftsAndLastPositionSurviveRestart() = withDatabase { path ->
        reopen(path) { state ->
            state.configureModel()
            state.open(state.chats.first { it.title == "东岸来信" })
            val chat = state.current
            chat.draft = "东岸\n'登船'"
            chat.select(chat.branches[1])
            assertEquals("", chat.draft)
            chat.draft = "西岸"
            state.start(Role.Nan)
            state.current.draft = "看星星"
        }
        reopen(path) { state ->
            assertNull(state.panel)
            assertTrue(state.modelReady)
            assertEquals(Role.Nan, state.current.role)
            assertEquals("看星星", state.current.draft)
            state.open(state.chats.first { it.title == "东岸来信" })
            val chat = state.current
            assertEquals("西岸", chat.draft)
            assertContains(chat.messages.last().text, "西岸")
            chat.select(chat.branches.first())
            assertEquals("东岸\n'登船'", chat.draft)
            chat.send(this)
            chat.stop()
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals("东岸来信", chat.title)
            assertEquals("", chat.draft)
            assertEquals("东岸\n'登船'", chat.messages.last().text)
            assertFalse(chat.active.awaitingFirstChunk)
            chat.select(chat.branches[1])
            assertEquals("西岸", chat.draft)
            assertEquals(2, chat.messages.size)
        }
    }

    @Test
    fun resumeAtHistoricalNodeAndContinueWithoutReplacingTheOldEnding() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            chat.select(chat.branches.last(), chat.messages.first().id)
            chat.draft = "在钟楼等我"
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(chat.inHistory)
            assertEquals(2, chat.active.id)
            assertEquals("那寄信的人是谁？", chat.messages.single().text)
            assertEquals("在钟楼等我", chat.draft)
            chat.select(chat.active)
            assertContains(chat.messages.last().text, "西岸")
            assertEquals("在钟楼等我", chat.draft)
            chat.select(chat.active, chat.messages.first().id)
            chat.send(this)
            chat.stop()
        }
        reopen(path) { state ->
            val chat = state.current
            assertFalse(chat.inHistory)
            assertEquals(3, chat.branches.size)
            assertEquals("在钟楼等我", chat.messages.last().text)
            assertEquals(chat.messages.first().id, chat.messages.last().parentId)
            chat.select(chat.branches[1])
            assertContains(chat.messages.last().text, "西岸")
            assertEquals("", chat.draft)
        }
    }

    @Test
    fun retryAfterExitReusesUserMessageAndKeepsNextDraft() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            val job = Job()
            chat.draft = "你好"
            chat.send(CoroutineScope(coroutineContext + job))
            chat.draft = "下一条"
            job.cancelAndJoin()
        }
        reopen(path) { state ->
            val chat = state.current
            assertFalse(chat.generating)
            assertTrue(chat.active.awaitingFirstChunk)
            assertEquals("你好", chat.messages.single().text)
            chat.retry(this)
            chat.retry(this)
            awaitReply(chat)
            chat.stop()
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(2, chat.messages.size)
            assertFalse(chat.messages.last().interrupted)
            assertFalse(chat.active.awaitingFirstChunk)
            assertEquals("下一条", chat.draft)
        }
    }

    @Test
    fun interruptedReplyStaysOnItsBranchWhenRegenerated() = withDatabase { path ->
        var partial = ""
        reopen(path) { state ->
            val chat = state.current
            val job = Job()
            chat.draft = "一封信"
            chat.send(CoroutineScope(coroutineContext + job))
            awaitReply(chat)
            chat.draft = "原分支"
            partial = chat.messages.last().text
            state.open(state.chats.last())
            job.cancelAndJoin()
        }
        reopen(path) { state ->
            assertEquals(Role.Yuan, state.current.role)
            val chat = state.chats.first { it.role == Role.Assistant && it.title == Role.Assistant.title }
            state.open(chat)
            assertFalse(chat.generating)
            assertTrue(chat.messages.last().interrupted)
            assertEquals(partial, chat.messages.last().text)
            val original = chat.active
            chat.regenerate(this, chat.messages.last())
            assertEquals("", chat.draft)
            chat.draft = "另一条分支"
            chat.select(original)
            awaitReply(chat)
            chat.stop()
        }
        reopen(path) { state ->
            val chat = state.current
            val original = chat.messages.last()
            assertEquals("原分支", chat.draft)
            assertTrue(original.interrupted)
            assertEquals(partial, original.text)
            chat.select(chat.branches[1])
            assertEquals("另一条分支", chat.draft)
            assertEquals(original.parentId, chat.messages.last().parentId)
            assertNotEquals(original.id, chat.messages.last().id)
            assertFalse(chat.messages.last().interrupted)
        }
    }

    @Test
    fun editSharedMessageCommitsOnceAndInvalidatesOnlyOldData() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            val original = chat.messages.first()
            val changes = mutableListOf<MessageEdited>()
            state.events.subscribe("failure") { error("subscriber") }
            state.events.subscribe("novel") { changes.add(it) }
            state.events.subscribe("timeline") { changes.add(it) }
            assertTrue(chat.saveExtension(original.id, "novel", MessageExtension(0, "旧选项")))
            assertTrue(chat.editMessage(original, original.text))
            assertTrue(changes.isEmpty())
            assertTrue(chat.editMessage(original, "明天在哪里会合？"))
            assertEquals(2, changes.size)
            assertEquals(listOf(true, false), changes.map { it.extensionInvalidated })
            assertTrue(changes.all { it.contentRevision == 1 && it.messageId == original.id && it.chatId == chat.id })
            assertNull(chat.messages.first().extension("novel"))
            assertTrue(chat.branches.all { it.messages.first().text == "明天在哪里会合？" })
            state.events.unsubscribe("timeline")
            assertTrue(chat.editMessage(chat.messages.first(), "码头在哪？"))
            assertFalse(chat.saveExtension(original.id, "novel", MessageExtension(1, "迟到的选项")))
            assertEquals(3, changes.size)
            assertEquals(2, chat.branches.size)
        }
        reopen(path) { state ->
            val chat = state.current
            val message = chat.messages.first()
            assertEquals(2, message.contentRevision)
            assertEquals("旧选项", message.extensions.getValue("novel").payload)
            assertNull(message.extension("novel"))
            assertTrue(chat.saveExtension(message.id, "novel", MessageExtension(2, "新选项")))
            chat.select(chat.branches.last())
            assertEquals("新选项", chat.messages.first().extension("novel"))
            assertEquals("码头在哪？", chat.buildPrompt()[1].text)
        }
    }

    @Test
    fun nestedForkUsesLastVisitedEndingAndIsolatesPersona() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            val east = chat.active
            val west = chat.branches.last()
            chat.draft = "我上船了"
            chat.send(this)
            chat.stop()
            chat.select(west)
            chat.select(east, east.messages[1].id)
            chat.returnToOrigin()
            assertSame(west, chat.active)
            chat.select(east, east.messages[1].id)
            state.selectPersona(state.library.items.first { it.id == "boat" })
            assertContains(chat.buildPrompt().first().text, "林舟")
            chat.draft = "我留在岸边"
            chat.send(this)
            chat.stop()
            val fork = chat.active
            assertEquals(3, chat.branches.size)
            assertEquals(2, chat.tree.siblings(chat.messages[1]).size)
            assertEquals(listOf("我上船了", "我留在岸边"), chat.tree.siblings(chat.messages.last()).map { it.message.text })
            assertEquals("boat", state.library.persona(chat))
            chat.select(east)
            assertEquals("rain", state.library.persona(chat))
            chat.select(fork)
            chat.select(west)
            assertEquals("rain", state.library.persona(chat))
            assertSame(fork, chat.tree.siblings(chat.messages.last()).first().target)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(5, chat.tree.rows().size)
            chat.select(chat.tree.siblings(chat.messages.last()).first().target)
            assertEquals("我留在岸边", chat.messages.last().text)
            assertEquals("boat", state.library.persona(chat))
            chat.select(chat.active, chat.messages.last().id)
            assertFalse(chat.inHistory)
        }
    }

    @Test
    fun restoredSharedNodeKeepsCurrentBranchAndDraft() {
        val chat = sampleState().chats.first { it.title == "东岸来信" }
        chat.select(chat.branches.last())
        chat.branches.forEach { it.visited = 0 }
        chat.draft = "西岸草稿"
        val shared = chat.tree.node(chat.messages.first().id)
        chat.select(shared.target, shared.message.id)
        assertEquals("西岸草稿", chat.draft)
        assertEquals(2, chat.active.id)
        chat.returnToOrigin()
        assertContains(chat.messages.last().text, "西岸")
    }

    @Test
    fun concurrentChatsHaveOneTaskPerConversation() = runBlocking {
        val state = sampleState()
        val (east, ferry) = state.chats.filter { it.role == Role.Lan }
        val original = east.active
        east.draft = "码头"
        east.send(this)
        ferry.draft = "船"
        ferry.send(this)
        east.select(east.branches.last())
        east.draft = "下一句"
        east.send(this)
        assertTrue(east.generating && ferry.generating)
        assertEquals("下一句", east.draft)
        awaitReply(east)
        assertTrue(original.messages.last().text.isNotBlank())
        assertContains(east.messages.last().text, "西岸")
        ferry.stop()
        assertTrue(east.generating)
        east.stop()
        assertFalse(original.messages.last().interrupted)
    }

    @Test
    fun renameDeletePinAndLastChatSurviveRestart() = withDatabase { path ->
        assertEquals("1234567890123456789🌊", firstLineTitle("1234567890123456789🌊末尾"))
        reopen(path) { state ->
            state.togglePin(Role.Xia)
            state.togglePin(Role.Lan)
            assertEquals(Role.Xia, state.frequentRoles.first())
            state.chats[2].rename("码头")
            assertTrue(state.deleteChat(state.chats[1]))
            state.start(Role.Yuan)
            assertEquals(state.chats.size, state.chats.distinctBy { it.id }.size)
        }
        reopen(path) { state ->
            assertEquals(Role.Xia, state.frequentRoles.first())
            assertTrue(state.chats.any { it.title == "码头" })
            assertFalse(state.chats.any { it.title == "星轨观测" })
            state.chats.toList().forEach { assertTrue(state.deleteChat(it)) }
            assertTrue(state.chats.isEmpty())
        }
        reopen(path) { state ->
            assertTrue(state.chats.isEmpty())
            assertTrue(state.library.personas.keys.none { it.chat != 0 })
        }
    }

    @Test
    fun shutdownKeepsHistoryReadableUntilBackgroundTasksFinish() = withDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        state.restore()
        state.open(state.chats.first { it.title == "东岸来信" })
        val chat = state.current
        val message = chat.messages.first()
        val expected = message.text
        var result: String? = null
        state.viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                chat.releasePages()
                result = message.text
            }
        }
        store.closeAfter(state)
        assertEquals(expected, result)
        assertNull(store.writer.awaitResult { true })
    }

    @Test
    fun failedEditDoesNotPublishOrReplaceTheMessage() = withDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        state.restore()
        state.open(state.chats.first { it.title == "东岸来信" })
        store.closeAfter(state)
        var events = 0
        state.events.subscribe("timeline") { events++ }
        val chat = state.chats.first { it.title == "东岸来信" }
        val before = chat.messages.first()
        assertFalse(chat.editMessage(before, "未保存的内容"))
        assertSame(before, chat.messages.first())

        val reply = chat.messages.last()
        chat.regenerate(this, reply, replace = true)
        withTimeout(5000) { while (chat.busy) delay(10) }
        assertEquals("保存失败，请重试", chat.notice)
        assertSame(reply, chat.messages.last())
        assertFalse(state.deleteMessage(reply))
        assertEquals("删除失败，请重试", chat.notice)
        assertSame(reply, chat.messages.last())
        assertEquals(0, events)
    }

    @Test
    fun regeneratingUserMessageForksAfterUserAndKeepsOriginalBranch() = withDatabase { path ->
        var userId = 0
        var originalReplyId = 0
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "周末计划" }
            state.open(chat)
            val user = chat.messages.first()
            userId = user.id
            originalReplyId = chat.messages[1].id
            chat.draft = "顺路吃点什么？"
            chat.send(this)
            awaitReply(chat)
            chat.stop()
            assertEquals(4, chat.messages.size)

            chat.regenerate(this, user)
            awaitReply(chat)
            chat.stop()
            assertEquals(2, chat.branches.size)
            assertEquals(2, chat.messages.size)
            assertEquals(userId, chat.messages.first().id)
            assertFalse(chat.messages.last().fromUser)
            assertEquals(userId, chat.messages.last().parentId)
            assertNotEquals(originalReplyId, chat.messages.last().id)
            assertEquals(2, chat.tree.siblings(chat.messages.last()).size)
            assertEquals(4, chat.branches[0].messages.size)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(2, chat.branches.size)
            assertEquals(2, chat.messages.size)
            assertEquals(userId, chat.messages.first().id)
            assertEquals(userId, chat.messages.last().parentId)
            assertNotEquals(originalReplyId, chat.messages.last().id)
            chat.select(chat.branches[0])
            assertEquals(4, chat.messages.size)
            assertEquals(originalReplyId, chat.messages[1].id)
        }
    }

    @Test
    fun replacingAndDeletingTailKeepsBranchAndDraftAcrossRestarts() = withDatabase { path ->
        var replyId = 0
        reopen(path) { state ->
            val chat = state.current
            chat.draft = "海边"
            chat.send(this)
            awaitReply(chat)
            chat.stop()
            val first = chat.messages.last()
            replyId = first.id
            assertTrue(chat.saveExtension(first.id, "old", MessageExtension(0, "旧数据")))
            val old = chat.messages.last()
            chat.draft = "下一条草稿"
            chat.active.summaries.add(MemorySummary(1, 2, 2, null, "旧摘要"))
            chat.regenerate(this, old, replace = true)
            withTimeout(3000) { while (chat.replacementStream?.messages?.isEmpty() == true) delay(10) }
            assertSame(old, chat.messages.last())
            chat.stop()
            assertNull(chat.replacementStream)
            assertSame(old, chat.messages.last())
            assertFalse(chat.active.summaries.single().stale)
            repeat(2) { index ->
                chat.regenerate(this, chat.messages.last(), replace = true)
                withTimeout(5000) { while (chat.busy) delay(10) }
                val current = chat.messages.last()
                assertEquals(first.id, current.id)
                assertEquals(first.parentId, current.parentId)
                assertEquals(index + 1, current.contentRevision)
                assertFalse(current.interrupted)
                assertNull(current.extension("old"))
                assertEquals(1, chat.branches.size)
                assertEquals(2, chat.messages.size)
                assertEquals("下一条草稿", chat.draft)
            }
            assertTrue(chat.active.summaries.single().stale)
            assertFalse(state.deleteMessage(old))
        }
        reopen(path) { state ->
            val chat = state.current
            val reply = chat.messages.last()
            assertEquals(2, reply.contentRevision)
            assertNull(reply.extension("old"))
            assertTrue(reply.text.endsWith("海边"))
            state.art.update(Illustration(chat.id, reply.id, 2, "海边"))
            assertTrue(state.deleteMessage(reply))
            withTimeout(3000) { while (chat.messages.size != 1 || state.art.list(chat.id, reply.id).isNotEmpty()) delay(10) }
            assertFalse(chat.saveExtension(reply.id, "late", MessageExtension(2, "迟到")))
            assertEquals("下一条草稿", chat.draft)
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(state.art.list(chat.id, replyId).isEmpty())
            val user = chat.messages.single()
            assertTrue(user.fromUser)
            chat.regenerate(this, user)
            awaitReply(chat)
            chat.stop()
            assertTrue(chat.messages.last().id > replyId)
            assertEquals(1, chat.branches.size)
            assertEquals("下一条草稿", chat.draft)
        }
    }

    @Test
    fun deletingSharedHistoryRebuildsOnlyTheCurrentPath() = withDatabase { path ->
        val store = ChatStore(path)
        val initial = AppState(false, store)
        initial.restore()
        val shared = listOf(
            ChatMessage(1, 0, false, "出发"),
            ChatMessage(2, 1, true, "去哪里？"),
            ChatMessage(3, 2, false, "钟楼", extensions = mapOf(
                tavernPageOwner(1) to MessageExtension(0, """{"messages":{"3:0":{"floor":3}}}""")
            ))
        )
        val east = Branch(1, shared + ChatMessage(4, 3, true, "走东门", senderId = "ink", sentAt = "昨天"), opening = 0)
        val west = Branch(2, shared + ChatMessage(5, 3, true, "走西门"), opening = 0)
        val saved = initial.createChat(Role.Lan, "删除测试", "", listOf(east, west))
        store.insert(listOf(saved))
        val summary = MemorySummary(1, 3, 3, null, "到钟楼")
        assertTrue(store.saveSummary(saved.id, 1, summary))
        assertTrue(store.saveSummary(saved.id, 2, summary))
        store.closeAfter(initial)

        reopen(path) { state ->
            val chat = state.chats.single { it.id == saved.id }
            state.open(chat)
            chat.draft = "明天见"
            state.selectPersona(state.library.items.single { it.id == "boat" })
            state.art.update(Illustration(chat.id, 3, 0, "钟楼"), byteArrayOf(1, 2))
            chat.select(chat.active, 3)
            assertTrue(state.deleteMessage(chat.messages[1]))
            assertEquals(listOf("出发", "钟楼"), chat.messages.map { it.text })
            assertTrue(chat.historyPosition > 5)
            assertEquals(2, chat.branches.size)
            assertEquals(listOf(1, 2, 3, 5), chat.branches.last().messages.map { it.id })
            assertEquals(1, chat.messages.last().parentId)
            assertEquals("明天见", chat.draft)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(saved.id, chat.id)
            val clock = chat.messages.last()
            assertEquals("钟楼", clock.text)
            assertEquals("""{"floor":3}""", TavernStory(chat.messages, 1).data(clock).toString())
            val picture = state.art.list(chat.id, clock.id).single()
            val original = state.art.list(chat.id, 3).single()
            assertNotEquals(picture.id, original.id)
            assertEquals(original.image, picture.image)
            assertTrue(chat.active.summaries.isEmpty())
            assertEquals(summary, chat.branches.last().summaries.single())
            chat.select(chat.active)
            assertEquals("boat", state.library.persona(chat))
            assertEquals("ink", chat.messages.last().senderId)
            assertEquals("昨天", chat.messages.last().sentAt)
            chat.select(chat.active, clock.id)
            assertTrue(state.deleteMessage(clock, following = true))
            assertFalse(chat.inHistory)
            assertEquals("出发", chat.messages.single().text)
            assertTrue(state.art.list(chat.id, clock.id).isEmpty())
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals("明天见", chat.draft)
            assertEquals(1, chat.active.id)
            assertTrue(state.deleteMessage(chat.messages.single()))
            assertTrue(chat.messages.isEmpty())
            assertEquals(-1, chat.active.opening)
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(chat.messages.isEmpty())
            assertEquals(-1, chat.active.opening)
            assertEquals("明天见", chat.draft)
            chat.select(chat.branches.last())
            assertEquals(0, chat.active.opening)
            assertEquals(listOf("出发", "去哪里？", "钟楼", "走西门"), chat.messages.map { it.text })
            assertEquals("钟楼", state.art.list(chat.id, 3).single().prompt)
        }
    }

    @Test
    fun deletionNeverActivatesUnrecordedVariableCommands() = runBlocking {
        for (stopped in listOf(true, false)) {
            val state = AppState(false)
            val path = listOf(ChatMessage(1, 0, true, "起点"), ChatMessage(2, 1, true, "追问"),
                ChatMessage(3, 2, false, "{{incglobalvar::trips}}{{setvar::n::1}}",
                    extensions = if (stopped) mapOf(StoppedReply to MessageExtension(0, "1")) else emptyMap()))
            val chat = state.createChat(Role.Assistant, "", "", listOf(Branch(1, path)))
            state.chats.add(0, chat)
            for (message in path.take(2).asReversed()) {
                assertTrue(state.deleteMessage(message))
                val story = TavernStory(chat.messages, 1)
                assertTrue(story.values.isEmpty())
                assertTrue(story.pendingGlobals.isEmpty())
            }
        }
    }

    @Test
    fun deletingEarlierMessageKeepsIndependentMemoriesAndSummaries() = withDatabase { path ->
        val store = ChatStore(path)
        val initial = AppState(false, store)
        initial.restore()
        val shared = listOf(ChatMessage(1, 0, false, "约定"), ChatMessage(2, 1, true, "绕路"),
            ChatMessage(3, 2, false, "抵达"))
        val current = shared + ChatMessage(4, 3, true, "进城")
        val saved = initial.createChat(Role.Lan, "回放", "", listOf(Branch(1, current), Branch(2, shared)))
        store.insert(listOf(saved))
        val manual = MemorySummary(1, 3, 1, null, "约定修订", manual = true)
        val evidence = MemorySource(2..2, mapOf(2 to "到达"))
        val stage = MemorySummary(2, 3, 3, null, "抵达", source = evidence, kind = SummaryKind.Stage)
        assertTrue(store.saveSummary(saved.id, 1, manual))
        assertTrue(store.saveSummary(saved.id, 1, stage))
        store.closeAfter(initial)
        reopen(path) { state ->
            val chat = state.chats.single { it.id == saved.id }
            state.open(chat)
            val log = state.plugins.native.log(chat)
            assertTrue(log.append(shared.take(1), listOf(Change(null, "旧约定"))))
            assertTrue(log.append(shared, listOf(Change("M1", null), Change(null, "手写"))))
            assertTrue(log.append(shared, listOf(Change(null, "绕路")), evidence = MemorySource(1..2)))
            assertTrue(log.append(shared, listOf(Change(null, "到达")), evidence = evidence))
            assertTrue(log.append(current, listOf(Change("M3", "手写修订"))))
            val progress = state.plugins.native.storage("memory", chat.id)
            progress.markChecked(current, 2..3)
            progress.put(batchKey(chat.preset.id, current[2], "location"), "0")
            progress.put(batchKey(chat.preset.id, current[2], "event"), "0,0")
            assertTrue(state.deleteMessage(chat.messages[1]))
            assertEquals(setOf(1, 2), progress.checkedIndices(chat.messages))
            assertEquals("0", progress.get(batchKey(chat.preset.id, shared.last(), "location")))
            assertEquals("0,0", progress.get(batchKey(chat.preset.id, shared.last(), "event")))
            assertEquals(listOf("手写修订", "到达"), log.at(chat.messages).map { it.content })
            assertEquals(listOf("手写", "绕路", "到达"), log.at(chat.branches.last().messages).map { it.content })
        }
        reopen(path) { state ->
            val chat = state.current
            val log = state.plugins.native.log(chat)
            val progress = state.plugins.native.storage("memory", chat.id)
            assertEquals(setOf(1, 2), progress.checkedIndices(chat.messages))
            assertEquals("0", progress.get(batchKey(chat.preset.id, chat.messages[1], "location")))
            assertNull(progress.get(batchKey(chat.preset.id, chat.messages[1], "event")))
            val shifted = MemorySource(1..1, mapOf(1 to "到达"))
            assertEquals(listOf("M3", "M5"), log.at(chat.messages).map { it.id })
            assertEquals("手写修订", log.at(chat.messages).first().content)
            assertEquals(shifted, log.position(chat).entries.last().source)
            assertEquals(listOf(manual.copy(at = 2), stage.copy(at = 2, covered = 2, source = shifted)),
                chat.active.summaries.toList())
            assertTrue(state.deleteMessage(chat.messages[1], following = true))
            assertEquals(manual.copy(at = 1), chat.active.summaries.single())
            assertEquals("旧约定", log.at(chat.messages).single().content)
        }
    }

    @Test
    fun deletingMiddleReplyKeepsUserTurnsAndRemapsHistory() = runBlocking {
        val state = AppState(false)
        val path = listOf(
            ChatMessage(1, 0, true, "出发"),
            ChatMessage(2, 1, false, "{{setvar::体力::9}}").withVariableCommands(),
            ChatMessage(3, 2, true, "爬山"),
            ChatMessage(4, 3, false, "{{addvar::体力::-2}}").withVariableCommands(),
            ChatMessage(5, 4, true, "休息")
        )
        val chat = state.createChat(Role.Assistant, "山路", "", listOf(Branch(1, path)))
        state.chats.add(0, chat)
        chat.select(chat.active, 4)
        chat.select(chat.active, 3)
        assertTrue(state.deleteMessage(path[1]))
        assertEquals(listOf("出发", "爬山"), chat.messages.map { it.text })
        chat.returnToOrigin()
        assertEquals(3, chat.messages.size)
        assertEquals("-2", TavernStory(chat.messages, 1).values["体力"])
        assertEquals("休息", chat.active.messages.last().text)
        assertTrue(state.deleteMessage(chat.messages.first(), following = true))
        assertTrue(chat.active.messages.isEmpty())
        assertFalse(chat.inHistory)
        assertEquals(1, chat.branches.size)
    }

    @Test
    fun sharedRepliesOpeningsAndHistoryCannotBeReplaced() = runBlocking {
        val state = AppState(false)
        val opening = ChatMessage(1, 0, false, "开场")
        val user = ChatMessage(2, 1, true, "问题")
        val reply = ChatMessage(3, 2, false, "回复")
        val first = Branch(1, listOf(opening, user, reply))
        val chat = state.createChat(Role.Assistant, "", "", listOf(first))
        assertFalse(chat.canReplaceReply(user))
        chat.select(first, user.id)
        assertFalse(chat.canReplaceReply(reply))
        chat.select(first)
        chat.branches.add(Branch(2, first.messages + ChatMessage(4, 3, true, "继续")))
        chat.regenerate(this, reply, replace = true)
        assertFalse(chat.busy)
        val start = Branch(3, listOf(ChatMessage(5, 0, false, "另一个开场")))
        chat.branches.add(start)
        chat.select(start)
        assertFalse(chat.canReplaceReply(start.messages.single()))
    }

    @Test
    fun regeneratingTailUserMessageGeneratesInPlaceWithoutFork() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            val job = Job()
            chat.draft = "先别急着走"
            chat.send(CoroutineScope(coroutineContext + job))
            chat.draft = "保留草稿"
            job.cancelAndJoin()
        }
        reopen(path) { state ->
            val chat = state.current
            val user = chat.messages.single()
            assertTrue(user.fromUser)
            assertTrue(chat.active.awaitingFirstChunk)
            chat.regenerate(this, user)
            awaitReply(chat)
            chat.stop()
            assertEquals(1, chat.branches.size)
            assertEquals(2, chat.messages.size)
            assertEquals(user.id, chat.messages.last().parentId)
            assertEquals("保留草稿", chat.draft)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(1, chat.branches.size)
            assertEquals(2, chat.messages.size)
            assertFalse(chat.active.awaitingFirstChunk)
            assertEquals("保留草稿", chat.draft)
        }
    }

    @Test
    fun rewindToEditRewindsToPreviousMessageAndAppendsDraft() = withDatabase { path ->
        reopen(path) { state ->
            state.start(Role.Lan)
            val chat = state.current
            val opening = chat.messages.single()
            assertFalse(chat.rewindToEdit(opening))
            assertFalse(chat.inHistory)

            chat.draft = "今晚去码头"
            chat.send(this)
            awaitReply(chat)
            chat.stop()
            val firstUser = chat.messages[1]
            val firstReply = chat.messages[2]

            assertTrue(chat.rewindToEdit(firstUser))
            assertTrue(chat.inHistory)
            assertEquals(listOf(opening.id), chat.messages.map { it.id })
            assertEquals("今晚去码头", chat.draft)

            chat.returnToOrigin()
            assertFalse(chat.inHistory)
            assertEquals(3, chat.messages.size)
            assertEquals("今晚去码头", chat.draft)

            chat.draft = "已有草稿"
            assertTrue(chat.rewindToEdit(firstUser))
            assertEquals("已有草稿\n今晚去码头", chat.draft)

            chat.returnToOrigin()
            chat.draft = "末尾换行\n"
            assertTrue(chat.rewindToEdit(firstUser))
            assertEquals("末尾换行\n今晚去码头", chat.draft)

            chat.draft = "改成明天去码头"
            chat.send(this)
            awaitReply(chat)
            chat.stop()
            assertFalse(chat.inHistory)
            assertEquals(2, chat.branches.size)
            assertEquals(opening.id, chat.messages[1].parentId)
            assertEquals("改成明天去码头", chat.messages[1].text)
            assertEquals(listOf(opening.id, firstUser.id, firstReply.id), chat.branches[0].messages.map { it.id })
        }
    }

    @Test
    fun rewindToEditOnFirstUserMessageWithoutOpeningPersistsHistoryStartAndPersona() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "周末计划" }
            state.open(chat)
            val firstUser = chat.messages.first()
            assertTrue(chat.rewindToEdit(firstUser))
            assertTrue(chat.inHistory)
            assertEquals(HistoryStart, chat.historyPosition)
            assertTrue(chat.messages.isEmpty())
            assertEquals("周末去哪儿？", chat.draft)
            state.selectPersona(state.library.items.first { it.id == "boat" })
            assertEquals("boat", state.library.persona(chat))
            assertContains(chat.buildPrompt().first().text, "林舟")
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(chat.inHistory)
            assertEquals(HistoryStart, chat.historyPosition)
            assertTrue(chat.messages.isEmpty())
            assertEquals("周末去哪儿？", chat.draft)
            assertEquals("boat", state.library.persona(chat))
            chat.draft = "周末去海边？"
            chat.send(this)
            awaitReply(chat)
            chat.stop()
        }
        reopen(path) { state ->
            val chat = state.current
            assertFalse(chat.inHistory)
            assertEquals(2, chat.branches.size)
            val newFirst = chat.messages.first()
            assertTrue(newFirst.fromUser)
            assertEquals(0, newFirst.parentId)
            assertEquals("周末去海边？", newFirst.text)
            assertEquals("boat", newFirst.senderId)
            assertEquals("boat", state.library.persona(chat))
            assertEquals(listOf("周末去哪儿？", "周末去海边？"), chat.tree.siblings(newFirst).map { it.message.text })
            chat.select(chat.branches[0])
            assertEquals("周末去哪儿？", chat.messages.first().text)
            assertEquals("rain", state.library.persona(chat))
        }
    }
}
