package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.TavernSession
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernContextTest {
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
                assertFalse("暗礁" in session.input.toString())
                val parts = listOf(PromptPart("system", "序章"), PromptPart("user", "出航"))
                suspend fun prompt() = state.tavern.prepareRequest(chat, chat.active, parts).map { it.text }
                assertEquals(listOf("序章", "起雾", "出航"), prompt())
                assertEquals(listOf("序章", "出航"), prompt())
                state.tavern.click(session, "port", "记录")
                val info = assertNotNull(chat.story).metadata
                assertEquals("向导", info["actor"]?.jsonPrimitive?.content)
                assertEquals("海港", info["author"]?.jsonPrimitive?.content)
                assertEquals("港务", info["script"]?.jsonPrimitive?.content)
                assertEquals("航线", info["book"]?.jsonPrimitive?.content)
                assertTrue(info.getValue("count").jsonPrimitive.int > 0)
                assertEquals("1", chat.storyVariables["visited"])
                assertEquals("码头", chat.messages.single().text)
            }
            reopen(path) { state ->
                val input = assertNotNull(TavernSession(state).input)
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
