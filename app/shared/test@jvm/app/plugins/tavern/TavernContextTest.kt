package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernContextTest {

    @Test
    fun profileAndBookEntriesFollowOnlyTheSelectedLibraryData() = runBlocking {
        val state = AppState(false)
        state.plugins.loadFrontend()
        val card = readCharacterCard("""{"name":"向导","first_mes":"出发",
            "character_book":{"name":"航线","entries":[{"comment":"码头","content":"旧码头"}]},
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"map","content":"getCharacter('current'); getWorldbookNames()"}]}}}
        """.encodeToByteArray())
        assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
        val session = TavernSession(state)
        suspend fun input() = assertNotNull(session.prepareInput())
        fun JsonObject.bookEntries() = getValue("books").jsonArray.single().jsonObject.getValue("entries").jsonArray

        val anonymous = input()
        val persona = Persona(name = "船长", bio = "领队")
        assertTrue(state.savePersona(persona, asDefault = true))
        assertSame(anonymous.getValue("profile"), input().getValue("profile"))
        state.selectPersona(persona.item)
        val before = input()
        assertEquals(JsonPrimitive(true), before.getValue("profile").jsonObject["defaultPersona"])

        assertTrue(state.savePersona(Persona(name = "旅客")))
        assertTrue(state.saveBook(WorldBook("other", "山路")))
        val other = input()
        assertSame(before.getValue("profile"), other.getValue("profile"))
        assertSame(before.bookEntries(), other.bookEntries())

        assertTrue(state.savePersona(persona.copy(bio = "领航员")))
        val updated = input()
        assertEquals(JsonPrimitive("领航员"), updated.getValue("profile").jsonObject["personaDescription"])
        assertSame(before.bookEntries(), updated.bookEntries())

        val book = assertNotNull(card.book)
        assertTrue(state.saveBook(book.copy(entries = listOf(book.entries.single().copy(text = "新码头")))))
        val edited = input()
        assertEquals(JsonPrimitive("新码头"), edited.bookEntries().single().jsonObject["content"])
        assertSame(updated.getValue("profile"), edited.getValue("profile"))
    }

    @Test
    fun sharedOpeningRetainsEachBranchVariablesAfterScriptEdit() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                val card = readCharacterCard("""{"name":"向导","first_mes":"码头"}""".encodeToByteArray())
                assertTrue(state.saveCharacter(card, true))
                state.panel = null
                val chat = state.current
                val session = TavernSession(state)
                val first = chat.messages.single()
                session.apply(first, """{"metadata":{"port":"east"},"chat":{"time":7},"messages":{"0":{"n":1}}}""")
                assertTrue(session.apply(first, """{"send":[{"at":1,"remove":0,"rows":[
                    {"role":"user","text":"登船"},{"role":"assistant","text":"出发"}]}]}"""))
                session.apply(first, """{"messages":{"0":{"n":2}}}""")
                assertTrue(session.apply(first, """{"send":[{"at":2,"remove":1,"rows":[{"role":"assistant","text":"返航"}]}]}"""))
                val fork = TavernSession(state)
                val shared = chat.messages.first()
                fork.apply(shared, """{"messages":{"0":{"n":3}}}""")
                assertTrue(fork.apply(shared, """{"send":[{"at":0,"remove":1,"rows":[{"role":"assistant","text":"东港"}]}]}"""))
                assertEquals(JsonPrimitive(3), chat.story!!.data(chat.messages.first()).jsonObject["n"])
                assertEquals(2, chat.branches.size)
            }
            reopen(path) { state ->
                val chat = state.current
                for ((index, branch) in chat.branches.withIndex()) {
                    chat.select(branch)
                    val first = chat.messages.first()
                    assertEquals("东港", first.text)
                    assertEquals(JsonPrimitive("east"), chat.story!!.metadata["port"])
                    assertEquals("7", chat.storyVariables["time"])
                    assertEquals(JsonPrimitive(index + 2), chat.story!!.data(first).jsonObject["n"])
                    chat.select(branch, first.id)
                    assertEquals(JsonPrimitive(1), chat.story!!.data(first).jsonObject["n"])
                }
            }
        }
    }

    @Test
    fun scriptOpeningEditsStayInTheChatAndRepeatedWritesKeepThePath() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            var chatId = 0
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                val card = readCharacterCard("""{"name":"向导","first_mes":"码头","alternate_greetings":["车站"]}""".encodeToByteArray())
                assertTrue(state.saveCharacter(card, true))
                state.panel = null
                val chat = state.current
                chatId = chat.id
                val session = TavernSession(state)
                val first = chat.messages.first()
                assertTrue(session.apply(first, """{"send":[{"at":1,"remove":0,"rows":[
                    {"role":"user","text":"登船"},{"role":"assistant","text":"出发"}]}]}"""))
                val ids = chat.messages.map { it.id }
                val branch = chat.active
                session.apply(first, """{"messages":{"0":{"port":1}}}""")
                fun batch(text: String) = """{"send":[
                    {"at":0,"remove":1,"rows":[{"role":"assistant","text":"$text"}]},
                    {"at":1,"remove":1,"rows":[{"role":"user","text":"登船"}]},
                    {"at":2,"remove":1,"rows":[{"role":"assistant","text":"出发","data":{"n":2}}]}]}"""
                repeat(3) { assertTrue(session.apply(first, batch("码头"))) }
                assertSame(first, chat.messages.first())
                assertTrue(session.apply(first, batch("新码头")))
                assertFalse(session.apply(first, batch("旧页面")))
                assertTrue(session.apply(chat.messages.first(), batch("新码头")))
                assertSame(branch, chat.branches.single())
                assertEquals(ids, chat.messages.map { it.id })
                assertEquals(1, chat.messages.first().contentRevision)
                assertEquals("新码头", chat.openingText(branch.opening))
                assertEquals("码头", chat.role.opening)
                assertEquals(JsonPrimitive(1), chat.story!!.data(chat.messages.first()).jsonObject["port"])
                assertEquals(JsonPrimitive(2), chat.story!!.data(chat.messages.last()).jsonObject["n"])
                chat.selectOpening(chat.openings.last())
                assertEquals("车站", chat.messages.single().text)
                chat.selectOpening(branch.opening)
                assertEquals(listOf("新码头", "登船", "出发"), chat.messages.map { it.text })
                state.start(chat.role)
                assertNotEquals(chatId, state.current.id)
                assertEquals("码头", state.current.messages.single().text)
            }
            reopen(path) { state ->
                val chat = state.chats.single { it.id == chatId }
                state.open(chat)
                assertEquals(2, chat.branches.size)
                assertEquals(listOf("新码头", "登船", "出发"), chat.messages.map { it.text })
                assertEquals("码头", chat.role.opening)
                assertEquals(JsonPrimitive(1), chat.story!!.data(chat.messages.first()).jsonObject["port"])
                assertEquals(JsonPrimitive(2), chat.story!!.data(chat.messages.last()).jsonObject["n"])
            }
        }
    }

    @Test
    fun openingRetainsPageStateAndOnlyRealHistoryChangesFork() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(readCharacterCard("""{"name":"向导","first_mes":"码头"}""".encodeToByteArray()), true))
                state.panel = null
                val chat = state.current
                val session = TavernSession(state)
                val first = chat.messages.single()
                session.apply(first, """{"metadata":{"port":"east"},"chat":{"time":7},"messages":{"0":{"n":1}}}""")
                assertTrue(session.apply(first, """{"send":[{"at":0,"remove":1,"rows":[{"role":"assistant","text":"东港"}]}]}"""))
                val opening = chat.messages.single()
                assertEquals(first.id, opening.id)
                assertEquals(JsonPrimitive("east"), chat.story!!.metadata["port"])
                assertEquals("7", chat.storyVariables["time"])
                assertEquals(JsonPrimitive(1), chat.story!!.data(opening).jsonObject["n"])
                assertTrue(session.apply(opening, """{"send":[{"at":1,"remove":0,"rows":[
                    {"role":"user","text":"登船"},{"role":"assistant","text":"出发"}]}]}"""))
                val before = chat.messages.toList()
                assertTrue(session.apply(opening, """{"send":[
                    {"at":0,"remove":1,"rows":[{"role":"assistant","text":"东港"}]},
                    {"at":1,"remove":1,"rows":[{"role":"user","text":"登船","data":{"n":2}}]},
                    {"at":2,"remove":1,"rows":[{"role":"assistant","text":"靠岸"}]}]}"""))
                assertEquals(2, chat.branches.size)
                assertEquals(before.take(2).map { it.id }, chat.messages.take(2).map { it.id })
                assertNotEquals(before.last().id, chat.messages.last().id)
                assertEquals("出发", chat.branches.first().messages.last().text)
                assertEquals("靠岸", chat.messages.last().text)
                assertEquals(JsonPrimitive(2), chat.story!!.data(chat.messages[1]).jsonObject["n"])
            }
        }
    }

    @Test
    fun scriptReadsActiveProfileAndPersistsMetadataWithoutChangingTheCard() = withDatabase { path ->
        val code = """
            replaceScriptButtons([{name:'记录'}])
            eventOnButton('记录', async () => {
                const ctx = SillyTavern.getContext()
                const card = await getCharacter('current')
                const profile = ctx.characters[ctx.characterId]
                const preset = getPreset('in_use')
                ctx.updateChatMetadata({note: card.description, actor: profile.name, author: profile.creator,
                    script: getScriptInfo(), count: preset.prompts.length, book: card.worldbook})
                ctx.chatMetadata.variables.visited = 1
                await ctx.saveMetadata()
                ctx.extensionSettings.route = 'east'
                await ctx.saveSettingsDebounced()
            })
            injectPrompts([{id:'fog', content:'起雾', role:'system', position:'in_chat', depth:1}], {once:true})
        """
        val card = readCharacterCard("""{"name":"向导","description":"领航员","first_mes":"码头","creator":"海港",
            "character_book":{"name":"航线","entries":[{"comment":"浅滩","content":"暗礁"}]},
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"port","info":"港务","content":${JsonPrimitive(code)}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.panel = null
                state.tavern.refresh()
                val chat = state.current
                val session = assertNotNull(state.tavern.session)
                val before = assertNotNull(session.prepareInput())
                assertFalse("暗礁" in before.toString())
                val parts = listOf(PromptPart("system", "序章"), PromptPart("user", "出航"))
                suspend fun prompt() = state.tavern.prepareRequest(chat, chat.active, parts).map { it.text }
                assertEquals(listOf("序章", "起雾", "出航"), prompt())
                assertEquals(listOf("序章", "出航"), prompt())
                state.tavern.click(session, "port", "记录")
                val after = assertNotNull(session.prepareInput())
                assertSame(before.getValue("profile"), after.getValue("profile"))
                assertSame(before.getValue("presetData"), after.getValue("presetData"))
                val info = assertNotNull(chat.story).metadata
                assertEquals("向导", info["actor"]?.jsonPrimitive?.content)
                assertEquals("海港", info["author"]?.jsonPrimitive?.content)
                assertEquals("港务", info["script"]?.jsonPrimitive?.content)
                assertEquals("航线", info["book"]?.jsonPrimitive?.content)
                assertTrue(info.getValue("count").jsonPrimitive.int > 0)
                assertEquals("1", chat.storyVariables["visited"])
                assertEquals("码头", chat.messages.single().text)
                val captain = Persona(name = "船长", bio = "领队")
                assertTrue(state.savePersona(captain))
                state.selectPersona(captain.item)
                val updated = assertNotNull(session.prepareInput())
                assertEquals(JsonPrimitive("船长"), updated["user"])
                assertEquals(JsonPrimitive("领队"), updated.getValue("profile").jsonObject["personaDescription"])
            }
            reopen(path) { state ->
                val input = assertNotNull(TavernSession(state).prepareInput())
                assertEquals(JsonPrimitive("领航员"), input.getValue("metadata").jsonObject["note"])
                assertContains(input.getValue("scopes").toString(), "east")
                assertEquals("1", state.current.storyVariables["visited"])
            }
        }
    }

    @Test
    fun localRawReadCannotReplaceProtectedRequestHistory() = withDatabase { path ->
        val code = """
            eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, request => {
                const raw = getChatMessages(0)[0].message
                insertOrAssignVariables({raw})
                request.messages = [{role:'assistant', content:raw}]
            })
        """
        val card = readCharacterCard("""{"name":"向导","first_mes":"出发<状态>仅展示</状态>",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"history","content":${JsonPrimitive(code)}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.library.globalScripts = listOf(io.github.kineks0_0.luminaweave.domain.regex.RegexScript(
                    find = "<状态>.*?</状态>", promptOnly = true))
                state.panel = null
                state.tavern.refresh()
                val chat = state.current
                val parts = chat.promptPlan(input = "下一站").compose().parts
                assertTrue(parts.any { it.text == "出发" })
                assertEquals(parts, state.tavern.prepareRequest(chat, chat.active, parts))
                assertEquals("出发<状态>仅展示</状态>", chat.storyVariables["raw"])
            }
        }
    }

    @Test
    fun rotatedRowsKeepTheirDataOnANewBranch() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(readCharacterCard("""{"name":"向导","first_mes":"码头"}""".encodeToByteArray()), true))
                state.panel = null
                val chat = state.current
                val session = TavernSession(state)
                val start = chat.messages.first()
                assertTrue(session.apply(start, """{"send":[{"at":1,"remove":0,"rows":[
                    {"role":"user","text":"登船","data":{"n":1}},{"role":"assistant","text":"出发","data":{"n":2}}]}]}"""))
                session.apply(start, """{"messages":{"1":{"n":3}}}""")
                assertEquals(JsonPrimitive(3), chat.story!!.data(chat.messages[1]).jsonObject["n"])
                assertTrue(session.apply(start, """{"metadata":{"port":"east"},"send":[{"at":1,"middle":2,"end":3,"remove":0,"rows":[]}]}"""))
                assertEquals(listOf("码头","出发","登船"), chat.messages.map { it.text })
                assertEquals(JsonPrimitive(2), chat.story!!.data(chat.messages[1]).jsonObject["n"])
                assertEquals(JsonPrimitive(3), chat.story!!.data(chat.messages[2]).jsonObject["n"])
                assertEquals(JsonPrimitive("east"), chat.story!!.metadata["port"])
                chat.select(chat.branches.first())
                assertEquals(listOf("码头","登船","出发"), chat.messages.map { it.text })
                assertTrue(chat.story!!.metadata.isEmpty())
            }
        }
    }
}
