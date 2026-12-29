package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSnapshot
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernWorker
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPages
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernHelperTest {
    @Test
    fun pagesShareTheInitialSnapshotAndApplyLaterUpdatesInPlace() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        fun snapshot(text: String) = TavernSnapshot(buildJsonObject {
            putJsonArray("messages") {
                addJsonObject { put("id", 4); put("name", "向导"); put("text", text); putJsonObject("data") {} }
            }
        })
        val text = "船票 \"甲板\"\n</script> \\ 🚢"
        val first = snapshot(text)
        val next = snapshot("到站")
        val bootstrap = "window.__lwUpdate = data => { window.__lwUpdate = ($helper)(data, 4, () => {}) };"
        val source = first.open(bootstrap).bufferedReader().use { it.readText() }
        assertEquals(first.update, first.open("").bufferedReader().use { it.readText() })
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}
            $source;
            const initial = window.getChatMessages(0)[0].message
            ${next.update};
            JSON.stringify([initial, window.getChatMessages(0)[0].message])
        """)
        assertEquals(buildJsonArray { add(text); add("到站") }, Json.parseToJsonElement(result))
    }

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
            JSON.stringify([events, actions, mvu.getCurrentMvuData().stat_data.页])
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
    fun publishingFloorChangesReusesTheDisplayAndKeepsPromptSnapshots() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                val card = readCharacterCard("""{"name":"向导","first_mes":"{{setvar::n::2}}出发{{getglobalvar::港口}}标记"}""".encodeToByteArray())
                assertTrue(state.saveCharacter(card, true))
                state.plugins.enableTavern(true)
                val chat = state.current
                val message = chat.messages.first()
                val session = TavernSession(state)
                val data = assertNotNull(session.prepareInput())
                val draft = assertNotNull(session.draft)
                val replay = assertNotNull(chat.storyReplay)
                val variables = chat.storyVariables
                val before = assertNotNull(chat.story)
                val first = Json.parseToJsonElement("""{"0":{"power":4}}""").jsonObject
                session.publish(session.preparePublication(data, first))
                val page = assertNotNull(session.snapshot)
                val power = "{{get_message_variable::stat_data.power}}"
                assertEquals("4", chat.story?.expand(power))
                assertContains(page.json, """"stat_data":{"power":4}""")

                val applied = Json.parseToJsonElement("""{"0":{"power":4},"applied":{"0":["标记"]}}""").jsonObject
                session.publish(session.preparePublication(data, applied))
                assertSame(page, session.snapshot)
                assertSame(replay, chat.storyReplay)
                assertSame(variables, chat.storyVariables)
                assertSame(draft, session.draft)
                assertEquals("出发标记", before.prompt(message))
                assertEquals("出发", chat.story?.prompt(message))

                val scopes = Json.parseToJsonElement("""{"global":{"港口":"东岸"}}""")
                val next = session.preparePublication(JsonObject(data + ("scopes" to scopes)), applied)
                session.publish(next)
                assertSame(assertNotNull(next.replay), chat.storyReplay)
                assertEquals("出发东岸标记", chat.displayText(message, 0))
                assertEquals("出发东岸", chat.story?.prompt(message))
                assertEquals("出发标记", before.prompt(message))
                assertEquals("2", chat.storyVariables["n"])
            }
        }
    }

    @Test
    fun scriptFailureKeepsTheLastUsablePageSnapshot() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                val card = readCharacterCard("""{"name":"向导","first_mes":"出发"}""".encodeToByteArray())
                assertTrue(state.saveCharacter(card, true))
                state.plugins.enableTavern(true)
                val session = TavernSession(state)
                val data = assertNotNull(session.prepareInput())
                session.publishFailure(data, "启动失败")
                assertFalse(session.loading)
                assertEquals(data, Json.parseToJsonElement(assertNotNull(session.snapshot).json))

                session.publish(session.preparePublication(data, buildJsonObject {}))
                assertNull(session.runtimeError)
                val ready = assertNotNull(session.snapshot)
                session.publishFailure(buildJsonObject {}, "更新失败")
                assertSame(ready, session.snapshot)
                assertSame(data, session.input)
            }
        }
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
            state.tavern.refresh()
            val session = assertNotNull(state.tavern.session)
            assertContains(session.snapshot!!.json, "days: 1")
            assertFalse("隐藏信息" in session.snapshot!!.json)
            state.updateChatBooks(ChatBooks(disabled = setOf(card.book!!.id)))
            state.tavern.refresh()
            assertFalse("days: 1" in state.tavern.session!!.snapshot!!.json)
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
            state.tavern.refresh()
            val session = assertNotNull(state.tavern.session)
            assertNotNull(session.snapshot)
            state.plugins.enableTavernHelper(false)
            assertNull(session.snapshot)
            assertFalse(session.apply(start, """{"draft":"不应写入"}"""))
            state.plugins.enableTavernHelper(true)
            assertContains(session.snapshot!!.json, "出发。")
            assertFalse("下山。" in session.snapshot!!.json)
            assertTrue(session.apply(start, """{"chat":{"体力":8},"messages":{"0":{"路线":"东"}},"draft":"向东"}"""))
            assertEquals("向东", chat.draft)
            assertTrue(session.apply(start, """{"draft":"过桥\n"}"""))
            assertTrue(session.apply(start, """{"draft":"上山"}"""))
            assertEquals("向东\n过桥\n上山", chat.draft)
            assertEquals("8", chat.storyVariables["体力"])
            assertEquals(start.text, chat.messages.first().text)
            assertTrue(chat.buildPrompt().any { "剩余 8" in it.text })
        }
        reopen(path) { state ->
            val chat = state.current
            state.tavern.refresh()
            val session = assertNotNull(state.tavern.session)
            val start = chat.messages.first()
            assertEquals("向东\n过桥\n上山", chat.draft)
            assertContains(session.snapshot!!.json, """"体力":8""")
            assertContains(session.snapshot!!.json, """"路线":"东"""")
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
        val bundled = readTavernFrontend()
        val plugin = bundled.copy(script = bundled.script.replace(dir.resolve("mvu.js").readText(), "function createTavernMvu() { return null }"))
        val helper = assertNotNull(plugin.tavernPages("<div>出发</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = []
            const state = {chatId: "1:0", user: "我", character: "向导", variables: {体力: 10},
                messages: [{id: 1, name: "向导", user: false, text: "出发。", data: {路线: "西"}}]}
            const update = ($helper)(state, 1, a => actions.push(a))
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

    @Test
    fun messageAndScriptVariablesAndListenersHaveSeparateOwners() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, log = [], actions = []
            const initial = {variables:{n:3}, scopes:{preset:{p:1},global:{n:1},character:{n:2}},
                messages:[{id:10,text:'a',data:{a:1}}, {id:11,text:'b',data:{n:4}},
                    {id:12,text:'c',data:{n:5}}, {id:13,text:'d',is_hidden:true,data:{n:6}}]}
            const update = ($helper)(initial, 11, a => actions.push(a))
            const a = update.scriptApi('a','A'), b = update.scriptApi('b','B')
            const latest = {type:'message',message_id:'latest'}
            log.push(window.getAllVariables(),window.getVariables(latest).n,window.getVariables({type:'message',message_id:-1}).n)
            window.replaceVariables({n:7},latest)
            const shared = () => log.push('a')
            a.eventOn('x', () => { throw Error('one') })
            a.eventOn('x',shared)
            b.eventOn('x',shared)
            b.eventClearAll()
            b.eventOnce('x', () => log.push('b'))
            await update.emit('x')
            await update.emit('x')
            for (const name of ['generation_started','generation_stopped']) {
                await update.emit(name,'normal')
                log.push(window.builtin.duringGenerating())
            }
            log.push(actions[0].messages)
            JSON.stringify(log)
        """)
        assertEquals("""[{"n":4,"a":1},5,6,"a","b","a",true,false,{"3":{"n":7}}]""", result)
    }

    @Test
    fun stscriptRunsLazyBlocksAndSendsOneAction() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>登船</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = []
            const update = ($helper)({variables:{},messages:[]}, null, action => actions.push(action))
            const ctx = update.scriptApi("ferry","渡船").SillyTavern.getContext()
            ctx.registerMacro("port", "雾港")
            const execution = await ctx.executeSlashCommandsWithOptions(
                '/setvar key=n 0 | /times 3 {: /incvar n :} | ' +
                '/if left=n rule=eq right=3 else={: /send 取消 :} {: /send {{port}}-{{getvar::n}} | /trigger :}')
            if (execution.isError) throw Error(execution.errorMessage)
            JSON.stringify(actions)
        """)
        assertEquals("""[{"chat":{"n":3},"send":"雾港-3","trigger":true}]""", result)
    }

    @Test
    fun slashPipesAndSwipesMatchHelperReadsImmediately() = runBlocking {
        val plugin = readTavernFrontend()
        val helper = assertNotNull(plugin.tavernPages("<div>船票</div>", "测试").single().helper)
        val result = plugin.runScript("测试", """
            const window = {addEventListener() {}}, actions = [], log = []
            const update = ($helper)({variables:{},messages:[{id:1,text:'a',data:{}}]}, 1, a => actions.push(a))
            const h = window.TavernHelper
            log.push(h.substitudeMacros('{{setglobalvar::v::1}}{{incglobalvar::v}}{{setvar::bag::[]}}{{addvar::bag::b}}{{getvar::bag}}'))
            log.push(await h.triggerSlash('/getglobalvar v | /setvar key=n | /incvar n | /echo "值={{pipe}}"'))
            log.push(await h.triggerSlash('/setvar key=obj index=x as=number 4 | /getvar index=x obj'))
            const received = []
            h.eventOn(h.tavern_events.MESSAGE_RECEIVED, async (i,type) => {
                await Promise.resolve()
                received.push(i + ':' + type)
            })
            await h.createChatMessages([{role:'system',is_hidden:true,message:'hide'},{role:'assistant',message:'b'}])
            if (received.join() !== '1:extension,2:extension') throw Error('消息事件')
            await h.setChatMessages([{message_id:-1,swipes:['b','c'],swipes_data:[{x:1},{x:2}],swipe_id:1}])
            log.push(h.getChatMessages(99)[0].data.x,h.getChatMessages(-99)[0].message,
                h.getChatMessages('0-2',{hide_state:'hidden',role:'system'}).length)
            await h.deleteChatMessages([1])
            log.push(h.getChatMessages(-1,{include_swipes:true})[0].swipes, h.getLastMessageId())
            await h.triggerSlash('/send 还剩{{getvar::n}} | /trigger')
            await Promise.resolve()
            const batch = actions.at(-1)
            log.push(batch.send.map(operation => [operation.at, operation.remove, operation.rows[0]?.text]), batch.trigger)
            JSON.stringify(log)
        """)
        assertEquals("""["2[\"b\"]","值=3","4",2,"a",1,["b","c"],1,[[1,1,null],[2,0,"还剩3"]],true]""", result)
    }

    @Test
    fun messageEditsAndLinkedWorldbookStayOnTheirBranch() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) { editBranch(path) }
    }

    private suspend fun editBranch(path: String) {
        val card = readCharacterCard("""{"name":"向导","description":"行程","first_mes":"出发",
            "character_book":{"name":"航线","entries":[{"comment":"码头","content":"旧码头","constant":true}]},
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"book","content":"getWorldbookNames()"}]}}}
        """.encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
            state.panel = null
            val chat = state.current
            val session = assertNotNull(state.tavern.session)
            val start = chat.messages.first()
            suspend fun entries() = session.prepareInput()!!.getValue("books").jsonArray.single().jsonObject.getValue("entries")
            val initial = entries()
            val add = """{"send":[{"at":1,"remove":0,"rows":[{"role":"user","text":"去码头"},
                {"role":"assistant","text":"抵达","data":{"pos":2}}]}]}"""
            assertFalse(session.write(null, Json.parseToJsonElement(add).jsonObject))
            assertEquals(1, chat.messages.size)
            assertTrue(session.apply(start, add))
            assertSame(initial, entries())
            val change = """{"chat":{"route":"dock"},"send":[{"at":1,"remove":1,"rows":[{"role":"system","text":"记录","is_hidden":true}]}]}"""
            assertTrue(session.apply(start, change))
            assertFalse(session.apply(start, add))
            assertEquals("dock", chat.storyVariables["route"])
            assertContains(TavernSession(state).prepareInput()!!["changes"].toString(), "message_updated")
            val next = TavernSession(state)
            val book = next.prepareInput()!!.getValue("books").jsonArray.single().jsonObject
            val name = book.getValue("name")
            val entry = book.getValue("entries").jsonArray.single().jsonObject
            assertEquals("same_as_global", entry["strategy"]!!.jsonObject["scan_depth"]!!.jsonPrimitive.content)
            val edited = JsonObject(entry + ("content" to JsonPrimitive("新码头")))
            next.apply(start, """{"books":{$name:[$edited]}}""")
            assertTrue(chat.buildPrompt().any { "新码头" in it.text })
            assertFalse(chat.buildPrompt().any { "记录" == it.text })
            assertContains(next.prepareInput()!!["messages"].toString(), """"pos":2""")
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(listOf("出发","记录","抵达"), chat.messages.map { it.text })
            assertTrue(chat.buildPrompt().any { "新码头" in it.text })
            chat.select(chat.branches.first())
            assertNull(chat.storyVariables["route"])
            assertEquals(listOf("出发","去码头","抵达"), chat.messages.map { it.text })
            assertTrue(chat.buildPrompt().any { "旧码头" in it.text })
        }
    }

    @Test
    fun globalMacrosAreNotReplayedAcrossRestarts() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","description":"行程",
            "first_mes":"{{incglobalvar::trips}}{{setvar::bag::[]}}{{addvar::bag::票}}"}""".encodeToByteArray())
        repeat(2) { i ->
            reopen(path) { state ->
                if (i == 0) {
                    state.plugins.enableTavern(true)
                    assertTrue(state.saveCharacter(card, true))
                }
                repeat(2) { state.tavern.refresh() }
                assertEquals("1", state.tavern.scopes.getValue("global")["trips"]!!.jsonPrimitive.content)
                assertEquals("""["票"]""", state.current.storyVariables["bag"])
            }
        }
    }
}
