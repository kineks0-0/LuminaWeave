package io.github.kineks0_0.luminaweave.app.plugins.tavern

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.sendFirstMessage
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.data.local.exchange.importPreset
import io.github.kineks0_0.luminaweave.data.local.exchange.exportPreset
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.readTavernHelper
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernWorkerTest {
    @Test
    fun lateBrowserScriptsReceiveOnlyTheActiveGenerationStart() = runBlocking {
        val branch = Branch(1, emptyList())
        for ((mode, end) in listOf("normal" to "generation_ended", "regenerate" to "generation_stopped")) {
            val live = async(start = CoroutineStart.UNDISPATCHED) { branch.scriptEvents.take(3).toList() }
            branch.tavernEvent("generation_started", JsonPrimitive(mode))
            branch.tavernEvent("stream_token_received", JsonPrimitive("text"))
            val late = async(start = CoroutineStart.UNDISPATCHED) { branch.scriptEvents.take(2).toList() }
            val page = async(start = CoroutineStart.UNDISPATCHED) { branch.tavernEvents.first() }
            branch.tavernEvent(end)
            val start = JsonArray(listOf(JsonPrimitive("generation_started"), JsonPrimitive(mode)))
            val token = JsonArray(listOf(JsonPrimitive("stream_token_received"), JsonPrimitive("text")))
            val finish = JsonArray(listOf(JsonPrimitive(end)))
            withTimeout(3000) {
                assertEquals(listOf(start, finish), late.await())
                assertEquals(finish, page.await())
                assertEquals(listOf(start, token, finish), live.await())
            }
            assertNull(branch.generationStart)
        }
    }

    @Test
    fun versionedModulesUseTheBundledLibraries() = runBlocking {
        val script = TavernScript("modules", "依赖", """
            import {get, clamp} from 'https://cdn.jsdelivr.net/npm/lodash-es@4.17.21/+esm'
            import JSON5 from 'https://esm.sh/json5@2.2.3?bundle'
            import {jsonrepair} from 'jsonrepair'
            import {applyPatch} from 'fast-json-patch'
            import {parse} from 'yaml'
            const data = JSON5.parse("{n:1,}")
            applyPatch(data, [{op:'replace', path:'/n', value:parse('n: 9').n}])
            insertOrAssignVariables({result:clamp(get(data,'n'),0,7), valid:JSON.parse(jsonrepair('{ok:true}')).ok})
        """, true)
        assertFalse(script.browser)
        assertTrue(script.copy(code = "import {ref} from 'vue'").browser)
        val worker = TavernWorker("依赖")
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"variables":{},"messages":[]}""")
            val chat = worker.drain().single().getValue("chat").jsonObject
            assertEquals(JsonPrimitive(7), chat["result"])
            assertEquals(JsonPrimitive(true), chat["valid"])
        } finally {
            worker.close()
        }
    }

    @Test
    fun cardsKeepScriptOrderAndDisabledFolders() {
        val scripts = readTavernHelper("""{"data":{"extensions":{"tavern_helper":{"scripts":[
            {"type":"folder","enabled":false,"scripts":[{"id":"child","content":"f()"}]},
            {"id":"dom","content":"document.title = 'page'"},
            {"id":"module","content":"import 'https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate@master/artifact/bundle.js'"}
        ]}}}}""").scripts
        assertEquals(listOf("child", "dom", "module"), scripts.map { it.id })
        assertFalse(scripts.first().enabled)
        assertTrue(scripts[1].browser)
        assertFalse(scripts[2].browser)
    }

    @Test
    fun legacyFoldersAndModernDefaultsAreDistinct() {
        val helper = readTavernHelper("""{"extensions":{"TavernHelper_scripts":[
            {"type":"folder","value":[{"id":"entry","enabled":true,"content":"```js\nrun()\n```","buttons":[{"name":"旧按钮"}]}]},
            {"type":"folder","scripts":[{"id":"new","content":"skip()"}]}
        ]}}""")
        assertEquals(listOf(true, true, false, false), helper.items.map { it.enabled })
        assertEquals("run()", helper.scripts.first().code)
        assertEquals("旧按钮", helper.scripts.first().buttons!!.single().jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun presetScriptsFollowSelectionPermissionAndExport() = withDatabase { path ->
        val settings = importPreset("""{"main_prompt":"出海","extensions":{"tavern_helper":{
          "variables":{"port":"A"},"scripts":[{"type":"folder","enabled":true,"scripts":[
            {"id":"map","enabled":true,"content":"if (!getScriptInfo()) replaceScriptInfo(getVariables({type:'preset'}).port)",
            "data":{"hidden":1},"button":{"enabled":true,"buttons":[{"name":"地图"}]},"export_with":{"data":false,"button":false}}
          ]}]}}}""").defaults
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                val previous = state.current.preset
                val preset = state.addPreset("海图", settings)
                state.selectPreset(preset)
                assertTrue(state.plugins.presetPermission(preset.id))
                assertTrue(state.tavern.session!!.scriptsAuthorized)
                state.tavern.refresh()
                val current = state.tavern.session!!
                assertEquals("A", current.scripts.single().info)
                assertEquals(listOf("地图"), current.buttons["map"])
                current.apply(null, """{"scopes":{"preset":{"port":"B"}}}""")
                val folder = state.current.presetHelper.items.first()
                state.plugins.setScriptEnabled(state.current, folder, false)
                assertFalse(current.scriptsAuthorized)
                assertTrue(state.tavern.session!!.scripts.isEmpty())
                state.plugins.setScriptEnabled(state.current, folder, true)
                val old = state.tavern.session!!
                state.selectPreset(previous)
                assertFalse(old.scriptsAuthorized)
                assertTrue(state.tavern.session!!.scripts.isEmpty())
                state.selectPreset(preset)
                assertTrue(state.tavern.session!!.scriptsAuthorized)
            }
            reopen(path) { state ->
                val preset = state.library.presets.single { it.title == "海图" }
                assertTrue(state.plugins.presetPermission(preset.id))
                val saved = state.library.settingsFor(preset)
                assertEquals("A", saved.tavernHelper.scripts.single().info)
                val exported = importPreset(saved.exportPreset("副本", preset.id, state.tavern.scopes)).defaults
                assertEquals(JsonPrimitive("B"), exported.tavernHelper.variables?.get("port"))
                assertTrue(exported.tavernHelper.scripts.single().data!!.isEmpty())
                assertTrue(exported.tavernHelper.scripts.single().buttons!!.isEmpty())
                assertTrue(state.plugins.presetPermission(state.copyPreset(preset, "副本").id))
            }
        }
    }

    @Test
    fun presetAndCharacterSeparateDuplicateIdsAndButtons() = withDatabase { path ->
        val ext = """{"tavern_helper":{"scripts":[{"id":"map","enabled":true,"content":"void 0"}]}}"""
        val card = readCharacterCard("""{"name":"领航员","first_mes":"起点","extensions":$ext}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card, true))
                val preset = state.addPreset("航线", importPreset("""{"main_prompt":"出海","extensions":$ext}""").defaults)
                state.selectPreset(preset)
                val session = state.tavern.session!!
                assertEquals(listOf("preset:map", "map"), session.scripts.map { it.id })
                session.apply(null, """{"buttons":{"map":[{"name":"角色"}],"preset:map":[{"name":"预设"}]},
                    "scopes":{"script:map":{"n":1},"script:preset:map":{"n":2}}}""")
                assertEquals(listOf("预设"), session.buttons["preset:map"])
                assertEquals(listOf("角色"), session.buttons["map"])
                assertEquals(JsonPrimitive(2), state.tavern.scopes["script:preset:${preset.id}:map"]?.get("n"))
                assertEquals(JsonPrimitive(1), state.tavern.scopes["script:${card.role.id}:map"]?.get("n"))
                session.apply(null, """{
                    "presetScriptTrees":[{"id":"preset:map","enabled":true,"content":"void 0","info":"航线"}],
                    "scriptTrees":[{"id":"map","enabled":true,"content":"void 0","info":"领航员"}]
                }""")
                val saved = state.current.presetHelper.scripts.single()
                assertEquals("map", saved.id)
                assertEquals("航线", saved.info)
                assertEquals("领航员", state.current.role.tavernScripts.single().info)
                state.plugins.allowCardScripts(card.role.id, false)
                assertTrue(state.tavern.session!!.scripts.single().preset)
                state.plugins.allowPresetScripts(preset.id, false)
                assertTrue(state.tavern.session!!.scripts.isEmpty())
            }
        }
    }

    @Test
    fun cardPermissionPrecedesFolderAndSessionChoices() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"航海","first_mes":"启程","extensions":{"tavern_helper":{"scripts":[
            {"type":"folder","enabled":true,"scripts":[{"id":"log","enabled":true,"content":"void 0"}]}
        ]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = false), true))
                assertTrue(state.tavern.session!!.scripts.isEmpty())
                val plugins = state.plugins
                plugins.allowCardScripts(card.role.id, true)
                val folder = card.role.tavernHelper.items.first()
                val session = state.tavern.session!!
                assertTrue(session.scriptsAuthorized)
                plugins.setScriptEnabled(state.current, folder, false)
                assertFalse(session.scriptsAuthorized)
                assertTrue(state.tavern.session!!.scripts.isEmpty())
                plugins.setScriptEnabled(state.current, folder, true)
                assertEquals("log", state.tavern.session!!.scripts.single().id)
                plugins.allowCardScripts(card.role.id, false)
            }
            reopen(path) { state ->
                assertEquals(false, state.plugins.cardPermission(card.role.id))
                assertTrue(state.tavern.session!!.scripts.isEmpty())
            }
        }
    }

    @Test
    fun chatBookAndDisplayChangesStayInTheirScopes() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"地图","first_mes":"起点","extensions":{"tavern_helper":{"scripts":[
            {"id":"map","enabled":true,"content":"getChatWorldbookName();retrieveDisplayedMessage(0)"}
        ]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                val session = state.tavern.session!!
                val first = state.current.storyPath.first()
                val action = """{"chatBook":{"name":"海图","create":true},"renderNode":"script-panel","display":{"${first.variableKey}":"港口"}}"""
                assertFalse(session.apply(first, action))
                assertTrue(state.library.worldBooks.values.none { it.title == "海图" })
                session.apply(null, action)
                assertEquals("港口", session.display.replacement(first))
                assertEquals("起点", first.text)
                assertEquals("海图", session.prepareInput()!!["books"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
            }
            reopen(path) { state ->
                val session = state.tavern.session!!
                assertNull(session.display.replacement(state.current.storyPath.first()))
                assertEquals("海图", session.prepareInput()!!["books"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
                state.sendFirstMessage()
                val old = assertNotNull(state.tavern.session)
                val binding = async(start = CoroutineStart.UNDISPATCHED) {
                    old.apply(null, """{"chatBook":{"name":"海图"}}""")
                }
                assertFalse(binding.isCompleted)
                state.start(old.chat.role)
                assertNotEquals(old.chat.id, state.current.id)
                val selection = state.library.chatBooks[state.current.id]
                binding.await()
                assertEquals(selection, state.library.chatBooks[state.current.id])
            }
        }
    }

    @Test
    fun scriptUpdatesItsInfoAndKeepsExportPolicy() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"海图","first_mes":"开局","extensions":{"tavern_helper":{"scripts":[
            {"id":"map","enabled":true,"content":"if (!getScriptInfo()) replaceScriptInfo('海岸线')",
            "data":{"hidden":1},"button":{"enabled":true,"buttons":[{"name":"地图"}]},"export_with":{"data":false,"button":false}},
            {"id":"other","enabled":false,"content":"void 0"}
        ]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card, true))
                state.tavern.refresh()
                assertEquals("海岸线", state.current.role.tavernScripts.first().info)
            }
            reopen(path) { state ->
                val role = state.current.role
                assertEquals("海岸线", role.tavernScripts.first().info)
                assertEquals(1, role.tavernScripts.first().data!!.size)
                val export = CharacterExport(role)
                val restored = readCharacterCard(export.json())
                val image = readCharacterCard(export.png())
                assertNull(image.allowCardScripts)
                assertEquals(restored.role.tavernHelper.trees, image.role.tavernHelper.trees)
                assertNull(restored.allowCardScripts)
                val scripts = restored.role.tavernScripts
                assertEquals(2, scripts.size)
                assertTrue(scripts.first().data!!.isEmpty())
                assertTrue(scripts.first().buttons!!.isEmpty())
                assertFalse(scripts.last().enabled)
            }
        }
    }

    @Test
    fun enabledScriptsReceiveRegexHtmlAndKeepTheOriginalMessage() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"航行","first_mes":"出航 面板","extensions":{
            "regex_scripts":[{"findRegex":"面板","replaceString":"<div><details><summary>状态</summary><button>启程</button></details></div>","placement":[2],"markdownOnly":true}],
            "tavern_helper":{"scripts":[{"id":"status","enabled":true,"content":"parent.document.querySelector('.mes button')"}]}
        }}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = false), true))
                val message = state.current.storyPath.first()
                val original = state.current.displayText(message, 0)
                assertTrue("<details>" in original)
                val input = state.current.displayInput(message, 0)
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val rendering = async {
                    state.renderCache.regex.compute(input) {
                        started.complete(Unit)
                        release.await()
                        input.render()
                    }
                }
                withTimeout(3000) { started.await() }
                state.plugins.allowCardScripts(card.role.id, true)
                val session = state.tavern.session!!
                val refresh = async(start = CoroutineStart.UNDISPATCHED) { state.tavern.refresh() }
                try {
                    assertTrue(session.loading)
                    assertNull(session.input)
                    assertNull(session.snapshot)
                    assertFalse(refresh.isCompleted)
                } finally {
                    release.complete(Unit)
                }
                assertEquals(original, rendering.await())
                refresh.await()
                val snapshot = assertNotNull(session.snapshot)
                assertSame(snapshot, session.snapshot)
                assertFalse(session.loading)
                val row = Json.parseToJsonElement(snapshot.json).jsonObject.getValue("messages").jsonArray.single().jsonObject
                assertEquals(row, session.input!!.getValue("messages").jsonArray.single())
                assertEquals(message.text, row["text"]!!.jsonPrimitive.content)
                assertEquals(original, row["display"]!!.jsonPrimitive.content)
                val css = "details button { color: green }"
                session.apply(message, buildJsonObject { put("displayStyle", css) }.toString())
                assertEquals("", session.displayStyle)
                val entry = session.display.entry(message, 0)
                assertEquals(original, state.renderCache.regex.read(entry.input.value))
                val misses = state.renderCache.regex.misses
                assertEquals(original, entry.visibleText())
                assertEquals(misses, state.renderCache.regex.misses)
                val frontend = session.frontend!!
                val pages = entry.pages(frontend, entry.visibleText(), "面板")
                val edited = original.replace("启程", "靠岸")
                val html = pages.single().html.replace("启程", "靠岸")
                session.allowInlinePages()
                session.apply(null, """{"renderNode":"other","display":{"${message.variableKey}":"忽略"}}""")
                assertNull(session.display.replacement(message))
                assertTrue(session.canRestorePanel(message))
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { session.awaitInitialPanel(message, 0) }
                assertFalse(waiting.isCompleted)
                session.apply(null, buildJsonObject {
                    put("displayStyle", css)
                    put("renderNode", "script-panel")
                    putJsonObject("display") { putJsonArray(message.variableKey) { add(html) } }
                }.toString())
                Snapshot.sendApplyNotifications()
                withTimeout(1000L) { waiting.await() }
                assertNull(session.display.replacement(message))
                assertEquals(html, session.display.panel(message, 0))
                assertFalse(session.canRestorePanel(message))
                state.panel = null
                val click = async(start = CoroutineStart.UNDISPATCHED) { session.branch.scriptEvents.first() }
                val fields = buildJsonObject { put("1", "东") }
                val action = buildJsonObject { put("displayClick", 2); put("displayFields", fields) }
                session.write(message, action)
                assertFalse(click.isCompleted)
                session.apply(message, action.toString())
                assertEquals(listOf(JsonPrimitive("__lwDisplayClick"), JsonPrimitive(message.variableKey),
                    JsonPrimitive(2), fields), withTimeout(1000) { click.await() }.toList())
                assertSame(pages, entry.cached(frontend, entry.visibleText()))
                assertNull(session.display.panel(message.copy(contentRevision = message.contentRevision + 1), 0))
                assertEquals(css, session.displayStyle)
                session.updateDisplay(buildJsonObject {
                    putJsonArray(message.variableKey) { add(JsonNull); add(html); add(JsonNull) }
                })
                assertNull(session.display.panel(message, 0))
                assertEquals(html, session.display.panel(message, 1))
                assertNull(session.display.panel(message, 2))
                val direct = buildJsonObject { putJsonArray(message.variableKey) { add("<div>航向</div>") } }
                session.updateDisplay(direct)
                assertEquals("<div>航向</div>", session.display.panel(message, 0))
                val other = async(start = CoroutineStart.UNDISPATCHED) { session.awaitInitialPanel(message, 1) }
                assertFalse(other.isCompleted)
                session.allowInlinePages(failed = true)
                Snapshot.sendApplyNotifications()
                withTimeout(1000L) { other.await() }
                assertFalse(session.waitingForPanel())
                assertSame(pages, entry.cached(frontend, entry.visibleText()))
                assertSame(session, state.tavern.session)
                session.apply(null, buildJsonObject {
                    put("displayStyle", "")
                    put("renderNode", "script-panel")
                    putJsonObject("display") { put(message.variableKey, edited) }
                }.toString())
                assertNull(session.display.panel(message, 0))
                assertEquals("", session.displayStyle)
                assertEquals(edited, entry.visibleText())
                val page = entry.pages(frontend, entry.visibleText(), "面板").single()
                assertTrue("<button>靠岸</button>" in page.html)
                session.apply(null, buildJsonObject {
                    put("renderNode", "script-panel")
                    putJsonObject("display") { put(message.variableKey, JsonNull) }
                }.toString())
                assertEquals(original, entry.visibleText())
                assertSame(pages, entry.cached(frontend, entry.visibleText()))
                assertEquals("出航 面板", message.text)
                assertTrue(session.display.hasDisplay(message))
                state.plugins.allowCardScripts(card.role.id, false)
                assertFalse(session.canRestorePanel(message))
                session.updateDisplay(direct)
                assertNull(session.display.panel(message, 0))
                assertEquals(original, state.current.displayText(message, 0))
            }
        }
    }

    @Test
    fun importedButtonsCanBeReadDuringSessionObservation() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"船员","first_mes":"出航","description":"向导",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"trip","content":"eventOnButton('登船', () => {})",
            "button":{"enabled":true,"buttons":[{"name":"登船","visible":true},{"name":"靠岸","visible":false}]}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                val buttons = snapshotFlow { state.tavern.session?.buttons }.first()
                assertEquals(listOf("登船"), buttons?.get("trip"))
                val session = state.tavern.session!!
                session.apply(null, """{"buttons":{"trip":[{"name":"出航"}]}}""")
                assertSame(session, state.tavern.session)
                assertEquals(listOf("出航"), session.buttons["trip"])
                val export = CharacterExport(state.current.role, state.tavern.scopes.toMap())
                val restored = readCharacterCard(export.json()).role.tavernScripts.single()
                assertEquals("出航", restored.buttons!!.single().jsonObject["name"]!!.jsonPrimitive.content)
            }
        }
    }

    @Test
    fun scriptActivationAndSwitchesAreScopedToTheChat() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"港口","description":"海路","first_mes":"登船",
            "extensions":{"tavern_helper":{"scripts":[{"id":"port","name":"码头","enabled":true,
            "content":"insertOrAssignVariables({port:'east'})"}]}}}""".encodeToByteArray())
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
            state.tavern.refresh()
            val chat = state.current
            assertEquals("east", chat.storyVariables["port"])
            val old = state.tavern.session!!
            val script = chat.role.tavernScripts.single()
            state.plugins.setScriptEnabled(chat, script, false)
            state.tavern.refresh()
            assertTrue(state.tavern.session!!.scripts.isEmpty())
            state.sendFirstMessage()
            state.start(chat.role)
            assertNotEquals(chat.id, state.current.id)
            assertTrue(state.plugins.scriptEnabled(state.current, script))
            assertFalse(old.apply(null, """{"chat":{"port":"wrong"}}"""))
            state.open(chat)
        }
        reopen(path) { state ->
            val chat = state.current
            assertFalse(state.plugins.scriptEnabled(chat, chat.role.tavernScripts.single()))
            assertEquals("east", chat.storyVariables["port"])
        }
    }

    @Test
    fun scriptSignalsReachPagesWithoutReplayingButtonsOrLocalListeners() = withDatabase { path ->
        val code = """
            replaceScriptButtons([{name:'启程'}])
            eventOn('route', () => triggerSlash('/incvar visits'))
            eventOnButton('启程', () => eventEmit('route', '东'))
        """
        val card = readCharacterCard("""{"name":"领航员","first_mes":"码头","description":"航线",
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"port","content":${JsonPrimitive(code)}}]}}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.plugins.enableTavern(true)
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.panel = null
                state.tavern.refresh()
                val session = assertNotNull(state.tavern.session)
                val page = async(start = CoroutineStart.UNDISPATCHED) { session.branch.tavernEvents.first() }
                state.tavern.click(session, "port", "启程")
                val signal = withTimeout(3000) { page.await() }
                assertEquals(listOf(JsonPrimitive("route"), JsonPrimitive("东")), signal.drop(2))
                assertEquals("1", state.current.storyVariables["visits"])
            }
        }
    }

    @Test
    fun readyCallbacksKeepTheirOwnerAndFailedModulesLeaveNoListeners() = runBlocking {
        val worker = TavernWorker("生命周期")
        val code = """
            const id = getScriptId()
            $(() => $(() => insertOrAssignVariables({['ready_'+id]:getScriptId()})))
            addEventListener('DOMContentLoaded', async () => {
                await Promise.resolve()
                insertOrAssignVariables({['dom_'+id]:getScriptId()})
            })
            addEventListener('load', () => insertOrAssignVariables({['load_'+id]:getScriptId()}))
            addEventListener('tick', () => insertOrAssignVariables({['tick_'+id]:getScriptId()}), {once:true})
        """
        val scripts = listOf("a","broken","b").map {
            TavernScript(it, it, if (it == "broken") code + "\nthrow Error('初始化中断')" else code, true)
        }
        try {
            worker.start(readTavernFrontend(), scripts, """{"messages":[],"variables":{}}""")
            worker.event("tick")
            val data = worker.drain().flatMap { it.getValue("chat").jsonObject.entries }.associate { it.key to it.value }
            val expected = buildMap {
                for (id in listOf("a","b")) for (event in listOf("ready","dom","load","tick")) {
                    put("${event}_$id", JsonPrimitive(id))
                }
            }
            assertEquals(expected, data)
            worker.event("tick")
            assertTrue(worker.drain().isEmpty())
        } finally {
            worker.close()
        }
    }

    @Test
    fun sameNamedButtonsAndAsyncRequestListenersUseTheirOwnScript() = runBlocking {
        val engine = TavernWorker("航线")
        val code = """
            appendInexistentScriptButtons([{name:'登船'}, {name:'登船'}])
            await updateScriptButtonsWith(async list => [...list, {name:'退票', visible:false}])
            eventOnButton('登船', async () => {
                await createChatMessages([{role:'user', message:getScriptId()}])
                await triggerSlash('/trigger')
            })
            eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
                await Promise.resolve()
                request.messages[0].content += getScriptId()
            })
        """
        try {
            val scripts = listOf("a", "b").map { TavernScript(it, it, code, true) }
            engine.start(readTavernFrontend(), scripts, """{"variables":{},"messages":[]}""")
            val buttons = engine.drain().flatMap { it.getValue("buttons").jsonObject.entries }.associate { it.key to it.value }
            assertEquals(setOf("a", "b"), buttons.keys)
            for (value in buttons.values) assertEquals(
                """[{"name":"登船","visible":true},{"name":"退票","visible":false}]""", value.toString())
            engine.event("script_button_a:登船")
            assertEquals("""{"send":"a","trigger":true}""", engine.drain().single().toString())
            val payload = Json.parseToJsonElement("""{"messages":[{"role":"user","content":"航线"}]}""").jsonObject
            assertEquals("""[{"role":"user","content":"航线ab"}]""", engine.prepareRequest(payload).toString())
            assertTrue(engine.drain().isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun moduleAndEventsRunWithoutWebView() = runBlocking {
        val plugin = readTavernFrontend()
        val engine = TavernWorker("测试")
        val scripts = listOf(TavernScript("trip", "行程", """
            import lodash from 'lodash'
            export const step = lodash.clamp(3, 0, 2)
            $(async () => {
                await waitGlobalInitialized('Mvu')
                insertOrAssignVariables({start: step})
                eventOn(tavern_events.MESSAGE_RECEIVED, i => {
                    insertOrAssignVariables({reply: getChatMessages(i)[0].message})
                })
            })
        """, true))
        val start = """{"chatId":"1:1","variables":{},"messages":[]}"""
        try {
            engine.start(plugin, scripts, start)
            assertEquals("""[{"chat":{"start":2}}]""", engine.drain().toString())
            val next = start.replace("[]", """[{"id":1,"text":"出发","data":{}}]""")
            engine.update(next)
            assertEquals("""[{"chat":{"reply":"出发"}}]""", engine.drain().toString())
            engine.update(next)
            assertTrue(engine.drain().isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun mvuSetterSharesDisplayChangesAndOnlyRecursesOnRequest() = runBlocking {
        val worker = TavernWorker("状态栏")
        val script = TavernScript("status", "联动", """
            const seen = []
            eventOn(Mvu.events.SINGLE_VARIABLE_UPDATED, async (stat, path, old, value) => {
                seen.push([path, old, value])
                if (path === 'hp') await Mvu.setMvuVariable({stat_data:stat}, 'hero.mp', 7, {reason:'联动'})
            })
            eventOn('check', async () => {
                const data = await Mvu.parseMessage("_.add('hp', -1);", {stat_data:{hp:5, hero:{mp:[3,'魔力']}}})
                const display = Mvu.getMvuVariable(data, 'hero.mp', {category:'display'})
                const delta = Mvu.getMvuVariable(data, 'hero.mp', {category:'delta'})
                const missing = await Mvu.setMvuVariable(data, 'hero.unknown', 0)
                await Mvu.setMvuVariable(data, 'hero.mp', 8, {is_recursive:true})
                insertOrAssignVariables({seen, display, delta, missing, hero:data.stat_data.hero})
            })
        """, true)
        try {
            worker.start(readTavernFrontend(), listOf(script), """{"messages":[{"id":1,"text":"状态","data":{}}],"variables":{}}""")
            worker.event("check")
            val chat = worker.drain().single().getValue("chat").jsonObject
            assertEquals("""[["hp",5,4],["hero.mp",7,8]]""", chat["seen"].toString())
            assertEquals(JsonPrimitive("3->7 (联动)"), chat["display"])
            assertEquals(chat["display"], chat["delta"])
            assertEquals(JsonPrimitive(false), chat["missing"])
            assertEquals("""{"mp":[8,"魔力"]}""", chat["hero"].toString())
        } finally {
            worker.close()
        }
    }

    @Test
    fun eventsWorldBooksAndOpeningSelectionUseTheCurrentSession() = runBlocking {
        val worker = TavernWorker("会话")
        val data = """{"chatId":"9:1","variables":{},"swipe":0,"swipes":["登船","返航"],
            "messages":[{"id":8,"text":"登船","data":{}}],
            "initvars":["<initvar>\ndistance: 3\n</initvar>"],
            "books":[{"name":"航线","sources":["Character"],"entries":[{"name":"码头","content":"起点"}]}]}"""
        val script = TavernScript("route", "航线", """
            const {primary} = await getCharWorldbookNames('current')
            const [entry] = await getWorldbook(primary)
            const [opening] = getChatMessages("0", { include_swipes: true })
            const order = []
            for (const name of ['GENERATION_STARTED', 'STREAM_TOKEN_RECEIVED', 'GENERATION_ENDED']) {
                eventOn(tavern_events[name], arg => order.push(arg))
            }
            eventOn(tavern_events.GENERATION_ENDED, async () => {
                const next = await Mvu.parseMessage("<UpdateVariable>_.add('distance',2);</UpdateVariable>", Mvu.getCurrentMvuData())
                if (Mvu.getMvuVariable(next, 'distance', {category:'delta'}) !== '3->5') throw Error('delta')
                if (substitudeMacros('{{get_message_variable::stat_data.distance}}') !== '3') throw Error('macro')
                await Mvu.setMvuVariable(next, 'distance', 6)
                if (Mvu.getMvuVariable(next, 'distance') !== 6 || Mvu.getCurrentMvuData().stat_data.distance !== 3) throw Error("parse")
                await Mvu.replaceCurrentMvuData(next)
                insertOrAssignVariables({entry:entry.content, name:opening.swipes[1], order})
                await setChatMessages([{message_id:0, swipe_id:1}])
                await createChatMessages([{role:'user',message:'齐备'}])
                await triggerSlash('/trigger')
            })
        """, true)
        try {
            worker.start(readTavernFrontend(), listOf(script), data)
            worker.event("generation_started", JsonArray(listOf(JsonPrimitive("normal"))))
            worker.event("stream_token_received", JsonArray(listOf(JsonPrimitive("文字"))))
            worker.event("generation_ended", JsonArray(listOf(JsonPrimitive(2))))
            val actions = worker.drain()
            assertEquals("6", actions.first().getValue("messages").jsonObject.getValue("0")
                .jsonObject.getValue("stat_data").jsonObject["distance"].toString())
            assertEquals("""{"entry":"起点","name":"返航","order":["normal","文字",2]}""",
                actions.firstNotNullOf { it["chat"] }.toString())
            assertEquals(1, actions.firstNotNullOf { it["opening"] }.jsonPrimitive.int)
            assertEquals("齐备", actions.single { "send" in it }["send"]!!.jsonPrimitive.content)
        } finally {
            worker.close()
        }
    }
    @Test
    fun eachListenerUsesItsOwnScriptDataAndDoesNotResetTheFloor() = runBlocking {
        val js = TavernWorker("变量")
        val source = """eventOn('step', async () => {
            const v = getVariables({type:'script'})
            const data = {stat_data:{hp:4}}
            if (!(await Mvu.reloadInitVar(data)) || await Mvu.reloadInitVar(data)) throw Error('reload')
            replaceVariables({index:v.index+1, hp:data.stat_data.hp}, {type:'script'})
        })"""
        try {
            js.start(readTavernFrontend(), listOf("a", "b").map { TavernScript(it, it, source, true) },
                """{"messages":[],"variables":{},"initvars":["hp: 5"],"scopes":{"script:a":{"index":0},"script:b":{"index":10}}}""")
            js.event("step")
            val vars = js.drain().flatMap { it.getValue("scopes").jsonObject.entries }.associate { it.key to it.value }
            assertEquals("""{"index":1,"hp":4}""", vars["script:a"].toString())
            assertEquals("""{"index":11,"hp":4}""", vars["script:b"].toString())
        } finally {
            js.close()
        }
    }

    @Test
    fun cardProvidedParserTakesPrecedenceAndDoesNotFallBackOnRejection() = runBlocking {
        val js = TavernWorker("自带 MVU")
        val script = TavernScript("mvu", "MVU", """
            initializeGlobal('Mvu', {...Mvu, async parseMessage(text, data) {
                if (text.includes('skip')) throw Error('skip')
                data.stat_data.hp += 3
                return data
            }})
        """, true)
        val data = """{"variables":{},"initvars":["hp: 5"],"messages":[
            {"id":1,"data":{},"text":"<UpdateVariable>_.add('hp',1);</UpdateVariable>"},
            {"id":2,"data":{},"text":"skip<UpdateVariable>_.add('hp',1);</UpdateVariable>"}
        ]}"""
        try {
            js.start(readTavernFrontend(), listOf(script), data)
            assertEquals("""{"hp":8}""", js.frames()["0"].toString())
            assertNull(js.frames()["1"])
            js.update(data)
            assertEquals("""{"hp":8}""", js.frames()["0"].toString())
        } finally {
            js.close()
        }
    }
}
