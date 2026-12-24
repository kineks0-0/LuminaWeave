package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.TavernSession
import io.github.kineks0_0.luminaweave.app.plugins.TavernWorker
import io.github.kineks0_0.luminaweave.domain.plugin.TavernScript
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class TavernHelperTest {
    @Test
    fun bundledPageReadsSelectedFloorAndEmitsOneAction() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = [], events = []
            const data = {messages: [{id: 4, name: "向导", text: "出发", data: {}},
                {id: 7, name: "小雨", text: "上山", user: true, data: {}}], variables: {体力: "10"}}
            const update = ($helper)(data, 4, action => actions.push(action))
            const {TavernHelper: api, SillyTavern, tavern_events} = window
            if (api.getCurrentMessageId() !== 0 || window.getLastMessageId() !== 1) throw Error("楼层")
            if (window.getChatMessages("0-{{lastMessageId}}", {role:"user"})[0].message !== "上山") throw Error("范围")
            const ctx = SillyTavern.getContext()
            if (ctx.chat[1].mes !== window.getChatMessages(-1)[0].message) throw Error("正文")
            const sub = window.eventOn(tavern_events.MESSAGE_RECEIVED, id => events.push(id))
            const reply = {id: 8, text: "还有一公里", data: {}}
            update({...data, messages: [...data.messages, reply]})
            sub.stop()
            if (events.join() !== "2" || actions.length) throw Error("消息事件")
            api.updateVariablesWith(v => ({...v, 体力: Number(v.体力) - 2}))
            window.insertOrAssignVariables({票: "甲板"}, {type: "message", message_id: 0})
            await window.triggerSlash("/send 剩下{{getvar::体力}} | /trigger")
            await Promise.resolve()
            JSON.stringify(actions)
        """)
        assertEquals("""[{"chat":{"体力":8},"messages":{"0":{"票":"甲板"}},"send":"剩下8","trigger":true}]""", result)
    }

    @Test
    fun draftAndTriggerCanBeIssuedSeparately() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = []
            const update = ($helper)({messages: [], variables: {}}, null, action => actions.push(action))
            await window.triggerSlash("/setinput 待编辑")
            await window.triggerSlash("/trigger")
            await Promise.resolve()
            JSON.stringify(actions)
        """)
        assertEquals("""[{"draft":"待编辑"},{"trigger":true}]""", result)
    }

    @Test
    fun pageWaitsForGlobalsAndUsesItsOwnMessageVariables() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>书页</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = [], events = []
            const install = $helper
            const state = {variables: {}, messages: [
                {id: 4, data: {stat_data: {页: 1}}}, {id: 9, data: {stat_data: {页: 8}}}
            ]}
            const update = install(state, 4, a => actions.push(a))
            const api = window.TavernHelper
            const mvu = await window.waitGlobalInitialized("Mvu")
            if (mvu !== window.Mvu || mvu.getCurrentMvuData().stat_data.页 !== 1) throw Error("当前楼层")
            if (mvu.getMvuData({type: "message", message_id: -1}).stat_data.页 !== 8) throw Error("末楼")
            const pending = api.waitGlobalInitialized("Book")
            window.initializeGlobal("Book", {name: "书"})
            if (await pending !== window.Book || await api.waitGlobalInitialized("Book") !== window.Book) throw Error("发布")
            const event = mvu.events.VARIABLE_UPDATE_ENDED
            api.eventOnce(event, value => events.push(value.stat_data.页))
            api.eventMakeFirst(event, () => events.push("开始"))
            update({...state, messages: [{id:4, data:{stat_data:{页:2}}}, state.messages[1]]})
            await Promise.resolve()
            api.eventClearEvent(event)
            await api.eventEmitAndWait(event)
            await mvu.replaceCurrentMvuData({stat_data:{页:3}})
            JSON.stringify([events, actions, mvu.getMvuData({type:"message"}).stat_data.页])
        """)
        assertEquals("""[["开始",2],[{"messages":{"0":{"stat_data":{"页":3}}}}],3]""", result)
    }

    @Test
    fun errorCatchedKeepsCallbackContextAndReportsSyncAndAsyncFailures() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, errors = []
            console.error = error => errors.push(error)
            const install = $helper
            install({}, 1, () => {})
            const wrapped = window.errorCatched(function(n) { return this.base + n })
            const failure = new Error("登船失败")
            let caught = 0
            try { window.errorCatched(() => { throw failure })() } catch (e) { if (e === failure) caught++ }
            try { await window.TavernHelper.errorCatched(async () => { throw failure })() } catch (e) { if (e === failure) caught++ }
            JSON.stringify([wrapped.call({base: 3}, 4), errors.length, caught])
        """)
        assertEquals("[7,2,2]", result)
    }

    @Test
    fun onlyInitialVariablesFromLinkedCharacterBooksReachThePage() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"书页","description":"行程","first_mes":"出发",
            "character_book":{"name":"行程表","entries":[
                {"comment":"[initvar] 起点","content":"days: 1","enabled":false},
                {"comment":"其他条目","content":"隐藏信息","enabled":true,"constant":true}
            ]}}""".encodeToByteArray())
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            state.plugins.enableTavern(true)
            val session = TavernSession(state)
            assertContains(session.snapshot!!, "days: 1")
            assertFalse("隐藏信息" in session.snapshot!!)
            state.updateChatBooks(ChatBooks(disabled = setOf(card.book!!.id)))
            assertFalse("days: 1" in session.snapshot!!)
        }
    }

    @Test
    fun permissionDraftAndVariablesSurviveReopening() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","description":"剩余 {{getvar::体力}}",
            "first_mes":"{{setvar::体力::10}}出发。","alternate_greetings":["下山。"]}""".encodeToByteArray())
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            state.plugins.enableTavern(true)
            val chat = state.current
            val start = chat.messages.first()
            val session = TavernSession(state)
            assertNotNull(session.snapshot)
            state.plugins.enableTavernHelper(false)
            assertNull(session.snapshot)
            assertFalse(session.apply(start, """{"draft":"不应写入"}"""))
            state.plugins.enableTavernHelper(true)
            assertContains(session.snapshot!!, "出发。")
            assertFalse("下山。" in session.snapshot!!)
            assertTrue(session.apply(start, """{"chat":{"体力":8},"messages":{"0":{"路线":"东"}},"draft":"向东"}"""))
            assertFalse(session.apply(start, """{"draft":"覆盖","chat":{"体力":4}}"""))
            assertEquals("向东", chat.draft)
            assertEquals("8", chat.storyVariables["体力"])
            assertEquals(start.text, chat.messages.first().text)
            assertTrue(chat.buildPrompt().any { "剩余 8" in it.text })
        }
        reopen(path) { state ->
            val chat = state.current
            val session = TavernSession(state)
            val start = chat.messages.first()
            assertEquals("向东", chat.draft)
            assertContains(session.snapshot!!, """"体力":8""")
            assertContains(session.snapshot!!, """"路线":"东"""")
            chat.selectOpening(chat.openings.last())
            assertNull(session.snapshot)
            assertFalse(session.apply(start, """{"draft":"旧网页"}"""))
            assertEquals("", chat.draft)
            assertTrue(chat.storyVariables.isEmpty())
        }
    }

    @Test
    fun runtimeAndHelperWorkWithoutMvuLayer() = runBlocking {
        val dir = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { it.resolve("shared/composeResources/files/plugins/luminaweave.tavern") }.first { it.isDirectory }
        val runtime = dir.resolve("runtime.js").readText()
        val helper = dir.resolve("helper.js").readText()
        val result = readTavernFrontend().runScript("测试", """
            $runtime
            $helper
            const window = {addEventListener() {}}, actions = []
            const state = {chatId: "1:0", user: "我", character: "向导", variables: {体力: 10},
                messages: [{id: 1, name: "向导", user: false, text: "出发。", data: {路线: "西"}}]}
            const rt = createTavernRuntime(state, 1, a => actions.push(a))
            const h = createTavernHelper(rt)
            const update = rt.boot(h, null)
            window.TavernHelper.replaceVariables({体力: 8})
            await window.TavernHelper.triggerSlash("/send 前进 {{getvar::体力}}")
            await Promise.resolve()
            JSON.stringify([window.Mvu === undefined, update.frames(), update.validate({}), actions])
        """)
        assertEquals("""[true,{},true,[{"chat":{"体力":8},"send":"前进 8"}]]""", result)
    }

    @Test
    fun upstreamCompatibleGlobalsMacrosAndVariableMerges() = runBlocking {
        val code = """
            import YAML from 'https://esm.sh/yaml'
            const parsed = YAML.parse('hp: 10\ntags: [a, b]')
            const dumped = window.YAML.stringify({title: '雾港'}, {defaultStringType: 'QUOTE_DOUBLE'}).trim()
            if (parsed.hp !== 10 || !dumped.includes('"雾港"')) throw Error('yaml')
            toastr.info('就绪', '测试')
            toastr.clear()
            if (SillyTavern.name1 !== '我' || SillyTavern.name2 !== '向导') throw Error('st-names')
            if (SillyTavern.chat.length !== 2 || SillyTavern.getContext().chatId !== '2:0') throw Error('st-ctx')
            SillyTavern.extensionSettings.theme = 'mist'
            SillyTavern.saveSettingsDebounced()
            if (!getTavernHelperVersion() || !getTavernVersion() || !getTavernHelperExtensionId()) throw Error('ver')
            if (getCurrentCharacterName() !== '向导' || getCurrentPersonaName() !== '我') throw Error('actors')
            if (getCurrentCharPrimaryLorebook() !== '航线' || getLorebooks().length !== 1 || getChatLorebook() !== null) throw Error('books')
            if (!getIframeName().startsWith('TH-script--compat--compat')) throw Error('iframe')
            if (iframe_events.MESSAGE_IFRAME_RENDER_ENDED !== 'message_iframe_render_ended') throw Error('iframe-events')
            if (Mvu.events.VARIABLE_INITIALIZED !== 'mag_variable_initialized') throw Error('mvu-event')
            if (builtin.duringGenerating() !== false || builtin.uuidv4().length !== 36) throw Error('builtin')
            registerVariableSchema(z.object({}), {type: 'chat'})
            let clicked = 0
            eventOnButton('起航', () => { clicked++ })
            await eventEmit(getButtonEvent('起航'))
            if (clicked !== 1) throw Error('button')
            const expanded = substitudeMacros('{{lastUserMessage}}|{{lastCharMessage}}')
            if (expanded !== '出发|收到') throw Error('macros:' + expanded)
            insertOrAssignVariables({stats: {hp: 10, mp: 5}, items: ['灯', '图']})
            insertOrAssignVariables({stats: {mp: 3}, items: ['罗盘']})
            insertVariables({stats: {hp: 99, luck: 7}, items: ['旧表']})
            const removed = deleteVariable('stats.mp')
            if (!removed.delete_occurred || deleteVariable('stats.missing').delete_occurred) throw Error('delete')
            insertOrAssignVariables({allScript: getAllVariables().flag, finalStats: getVariables().stats, finalItems: getVariables().items})
        """
        val script = TavernScript("compat", "compat", code, true)
        assertFalse(script.browser)
        val worker = TavernWorker("兼容")
        val snapshot = """{"chatId":"2:0","user":"我","character":"向导","variables":{},
            "scopes":{"script:compat":{"flag":"ok"}},
            "books":[{"name":"航线","sources":["Character"],"entries":[]}],
            "messages":[
                {"id":1,"name":"我","user":true,"text":"出发","data":{}},
                {"id":2,"name":"向导","user":false,"text":"收到","data":{}}
            ]}"""
        try {
            worker.start(readTavernFrontend(), listOf(script), snapshot)
            val actions = worker.drain()
            val scopes = actions.firstNotNullOf { it["scopes"] }.toString()
            assertContains(scopes, "\"theme\":\"mist\"")
            val chat = actions.firstNotNullOf { it["chat"] }.toString()
            assertContains(chat, "\"allScript\":\"ok\"")
            assertContains(chat, "\"finalStats\":{\"hp\":10,\"luck\":7}")
            assertContains(chat, "\"finalItems\":[\"罗盘\"]")
        } finally {
            worker.close()
        }
    }
}
