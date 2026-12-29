package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.request.composeRequest
import io.github.kineks0_0.luminaweave.data.local.exchange.*
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.*
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import java.io.File
import kotlinx.coroutines.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.test.*

class TavernCompatibilityTest {
    private val bookJson = """{"name":"潮汐","entries":{
        "9":{"comment":"航线","key":["/dock/i"],"keysecondary":["/TICKET/i"],"selective":true,
            "content":"末班船去灯塔","position":4,"role":2,"depth":1,"scanDepth":2,"sticky":1,"cooldown":1},
        "4":{"key":["灯塔"],"content":"东岸","delayUntilRecursion":true,"position":7,"outletName":"岸"},
        "5":{"key":["/a/b"],"content":"路径","use_regex":false},
        "2":{"key":["/[/i"],"content":"坏规则"}
    }}"""
    private val presetJson = """{"name":"夜航","prompts":[
        {"identifier":"chatHistory","marker":true},
        {"identifier":"note","name":"船期","content":"{{setvar::a::明天}}{{getvar::a}}，{{outlet::岸}}","role":"user"},
        {"identifier":"unused","content":"备用"},
        {"identifier":"off","content":"停用","enabled":false}],
        "prompt_order":[{"character_id":100000,"order":[]},{"character_id":100001,"order":[
        {"identifier":"chatHistory"},{"identifier":"note"},{"identifier":"off","enabled":true}]}],
        "extensions":{"regex_scripts":[{"id":"night","scriptName":"夜航","findRegex":"夜","replaceString":"晚","placement":[1]}]}}"""

    @Test
    fun replacementsAndScope() {
        val script = RegexScript(name = "测试", find = "/(?<place>Dock!)/gi", replace = "[$1][$<place>][{{match}}][$&][$$]",
            trim = listOf("!"), targets = listOf(2), markdownOnly = true)
        val value = "[dock][dock][dock][dock][$] [Dock][Dock][Dock][Dock][$]"
        assertEquals(value, script.transform("dock! Dock!"))
        val rules = listOf(script)
        assertEquals(rules, rules.scriptsJson().scripts())
        assertEquals("dock!", rules.applyScripts("dock!", Target.Reply, 0))
        assertEquals(value, rules.applyScripts("dock! Dock!", Target.Reply, 0, display = true))
        assertEquals("X dock", script.copy(find = "/dock/i", replace = "X").transform("DOCK dock"))
        assertEquals("X", script.copy(find = "/^{{user}}$/", substitute = 2, replace = "X").transform("a.b") {
            it.replace("{{user}}", "a.b")
        })
        assertEquals("dock", script.copy(find = "/[abc/").transform("dock"))
        assertEquals("a\nb", script.copy(find = "/^x(.*)/s", replace = "$1").transform("xa\nb"))
        val thought = RegexScript(find = "x", replace = "y", targets = listOf(6))
        assertEquals("x<think>y</think>", listOf(thought).applyScripts("x<think>x</think>", Target.Reply, 0))
    }

    @Test
    fun streamingRetainsProseBetweenPagesAndNonHtmlCode() {
        val code = "```js\nconst text = '<div>示例</div>'\n```"
        val panel = "<div><div>状态</div><script>const end = '</div>'</script></div>"
        val fence = "\\`\\`\\`"
        val document = "${fence}html\n\\<p>面板\\</p>\n$fence"
        val rule = RegexScript(find = "(?<line>正文)", replace = "$panel$1\n$document\n$<line>\n$code")
        val input = DisplayInput("正文", listOf(rule), Target.Reply, "", null)
        assertEquals("${HtmlSlot}正文\n$HtmlSlot\n正文\n$code", input.stream(web = true))
        assertEquals("${panel}正文\n$document\n正文\n$code", input.render())
        assertSame(rule.streaming, rule.streaming)
    }

    @Test
    fun streamingFoldsPagesOpenedAndClosedByDifferentRules() {
        for ((open, close) in listOf("<div>" to "</div>", "<script>" to "</script>",
            "<style>" to "</style>", "```html\n" to "\n```")) {
            val rules = listOf(RegexScript(find = "开始", replace = open), RegexScript(find = "结束", replace = close))
            val input = DisplayInput("前文开始内容结束后文", rules, Target.Reply, "", null)
            assertEquals("前文${HtmlSlot}后文", input.stream(web = true))
            assertEquals("前文${open}内容${close}后文", input.render())
        }
    }

    @Test
    fun streamingOffsetsPreserveCapturedSuffixesAcrossPagesAndFailedRules() {
        val raw = "开头<div>网页</div>书店。门铃"
        val offsets = DisplayOffsets(raw)
        val rule = RegexScript(find = "书店。(门铃)", replace = "旧书店。$1")
        val shown = DisplayInput(raw, listOf(rule), Target.Reply, "", null).stream(true, offsets)
        assertEquals("开头${HtmlSlot}旧书店。门铃", shown)
        val boundary = raw.indexOf("门铃")
        assertEquals(shown.indexOf("门铃"), offsets.position(boundary))
        val broken = RegexScript(find = "开|门", replace = "$&字")
        assertEquals(shown, broken.transform(shown, offsets) { if (it.startsWith("门")) error("无效替换") else it })
        assertEquals(shown.indexOf("门铃"), offsets.position(boundary))
    }

    @Test
    fun foldingStartsBeforeHtmlIsCompleteAndKeepsConsecutivePanelsSeparate() {
        val prefix = "开头\n"
        val fence = "```HTML\n"
        val expected = "$prefix$HtmlSlot"
        for (open in listOf(fence, "$fence<html><div>", "<div>内容", "<style>div{color:red}", "<script>let value = '")) {
            assertEquals(expected, (prefix + open).foldStreamingHtml())
        }
        val panel = "<style>div{}</style>\n<div><div>状态</div></div><script>show()</script>"
        assertEquals("$expected\n后续", "$prefix$panel\n后续".foldStreamingHtml())
        val page = "$fence<html>页面</html>\n```"
        assertEquals("$expected\n$HtmlSlot", "$prefix$page\n$page".foldStreamingHtml())
        val other = "```js\nconst text = '<div>例子</div>'"
        assertEquals(other, other.foldStreamingHtml())
    }

    @Test
    fun worldBookKeysExpandForEachChatAndPreserveTheImportedPattern() {
        val key = "/{{user}}(?:的)?(?:成长|进步|潜力|晋升| 发展|蜕变|未来)/"
        val book = importBook("""{"entries":[
            {"key":["$key"],"selective":true,"keysecondary":["{{CHAR}}"],"content":"{{user}}的记录"},
            {"key":["{{user}}"],"selective":true,"keysecondary":["/^{{char}}$/i"],"content":"相遇"},
            {"key":["/{{user}}(/"],"content":"坏规则"}
        ]}""")
        assertTrue(book.entries.take(2).all { it.enabled && it.unsupported == null })
        assertTrue(book.entries.last().enabled)
        assertNotNull(book.entries.last().unsupported)
        val input = PromptInput("A.B+的成长", listOf(ChatMessage(1, 0, false, "lan(1)")),
            Role.Lan.copy(title = "Lan(1)"), Persona(name = "A.B+"), listOf(book))
        fun hits(value: PromptInput) = ChatComponents.worldBooks.evaluate(value).parts.map { it.text }
        assertEquals(listOf("A.B+的记录", "相遇"), hits(input))
        assertTrue(hits(input.copy(turn = "AxBB的成长")).isEmpty())
        assertTrue(hits(input.copy(role = Role.Nan)).isEmpty())
        val other = input.copy(persona = Persona(name = "小雨"))
        assertTrue(hits(other).isEmpty())
        assertEquals(listOf("小雨的记录", "相遇"), hits(other.copy(turn = "小雨进步")))
        assertEquals(key, importBook(book.exportJson()).entries.first().keys.single())
    }

    @Test
    fun variableKeysUseTheCurrentStoryAndDoNotMatchEmptyValues() {
        val book = importBook("""{"entries":[
            {"key":["{{getvar::place}}"],"content":"地名"},
            {"key":["{{getvar::place}}"],"use_regex":true,"content":"正则"}
        ]}""")
        val story = TavernStory(listOf(ChatMessage(1, 0, false, "{{setvar::place::A.B}}")))
        fun hits(turn: String, context: TavernStory) = ChatComponents.worldBooks.evaluate(
            PromptInput(turn, books = listOf(book), story = context)).parts.map { it.text }
        assertEquals(listOf("地名", "正则"), hits("A.B", story))
        assertTrue(hits("AxB", story).isEmpty())
        assertTrue(hits("A.B", TavernStory(emptyList())).isEmpty())
    }

    @Test
    fun reopeningOnlyRestoresRulesBlockedByMacroValidation() = withDatabase { path ->
        val key = "/{{user}}的成长/"
        val book = importBook("""{"entries":[
            {"key":["$key"],"content":"已锁定","order":2},
            {"key":["$key"],"content":"原书停用","disable":true,"order":1},
            {"key":["$key"],"content":"手动停用","order":3}
        ]}""")
        val error = "无效的正则：$key"
        val old = book.entries.mapIndexed { i, entry ->
            if (i == 2) entry.copy(enabled = false)
            else entry.copy(enabled = false, unsupported = error, originalRule = error)
        }
        reopen(path) { state ->
            assertTrue(state.saveBook(book.copy(entries = listOf(old[0], old[1].copy(text = "已编辑"), old[2]))))
        }
        reopen(path) { state ->
            val entries = state.library.worldBooks.getValue(book.id).entries
            assertEquals(listOf(false, true, false), entries.map { it.enabled })
            assertEquals("已编辑", entries[1].text)
            assertTrue(entries.all { it.unsupported == null && it.originalRule == null })
        }
    }

    @Test
    fun independentBookOrdersDepthAndRecursion() {
        val book = importBook(bookJson)
        val exported = importBook(book.exportJson())
        assertEquals(book.entries, exported.entries)
        assertNotNull(book.entries.last().unsupported)
        val path = listOf(ChatMessage(1, 0, false, "ticket"))
        val settings = importPreset(presetJson).defaults
        assertEquals(listOf("备用"), settings.unusedTexts.map { it.text })
        val options = ScanOptions(path = path, recursion = 2)
        val plan = PromptPlan(Role.Lan, null, path, "DOCK", listOf(book), settings, scan = options)
        val result = plan.compose(debug = true)
        assertEquals(listOf("ticket", "末班船去灯塔", "DOCK", "明天，东岸"), result.parts.takeLast(4).map { it.text })
        assertEquals("assistant", result.parts.first { it.text == "末班船去灯塔" }.role)
        assertEquals(result.parts, plan.compose().parts)
        assertEquals(1, result.activations.size)
        assertTrue(plan.compose(recent = 0).parts.none { "灯塔" in it.text })
        assertTrue(PromptPlan(plan.input.copy(scan = options.copy(budget = 1)), plan.components)
            .compose().parts.none { it.purpose == PromptPurpose.WorldBook })
        val literal = PromptPlan(Role.Lan, null, emptyList(), "/a/b", listOf(book)).compose()
        assertTrue(literal.parts.any { it.text == "路径" })
    }

    @Test
    fun scopeOrderRestartAndOriginalMessages() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"小舟","description":"船夫","extensions":{"regex_scripts":[
            {"id":"card","scriptName":"卡片","placement":[1],"findRegex":"晚","replaceString":"暮","promptOnly":true}
        ]}}""".encodeToByteArray())
        val model = ChatModel("test", "service", "local", 4096, 512)
        val captured = mutableListOf<List<PromptPart>>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit,
                effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
                captured.add(parts)
                onSent()
                onText("回复")
                return null
            }
        }
        val book = importBook(bookJson)
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                assertTrue(state.saveCharacter(card, true))
                assertTrue(state.saveBook(book, global = true))
                state.configureModel(model.item(""), ChatService("service", "测试", "http://localhost", ""), model)
                state.updateScripts(listOf(RegexScript(name = "全局", find = "日", replace = "夜", targets = listOf(1))))
                val preset = importPreset(presetJson)
                state.selectPreset(state.addPreset(preset.title, preset.defaults))
                state.updateRecursion(2)
                val chat = state.current
                chat.draft = "日 dock ticket"
                val preview = chat.preview
                assertEquals("暮 dock ticket", preview.parts.single { it.purpose == PromptPurpose.Turn }.text)
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertEquals(preview.parts, captured.first())
                assertEquals("日 dock ticket", chat.messages.first().text)
                assertEquals("晚 dock ticket", chat.displayText(chat.messages.first(), 1))
                assertEquals(1, chat.promptPlan(input = "继续").compose().parts.count { it.text == "末班船去灯塔" })
                chat.draft = "继续"
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
            }
            reopen(path, client) { state ->
                val chat = state.current
                assertEquals(book.entries, state.library.worldBooks.getValue(book.id).entries)
                assertEquals(3, chat.scripts.size)
                assertEquals(2, state.library.recursionSteps)
                assertEquals("晚 dock ticket", chat.displayText(chat.messages.first(), 3))
                assertEquals(captured.last(), chat.lastRequest?.parts)
                assertTrue(chat.buildPrompt(input = "dock ticket").none { it.text == "末班船去灯塔" })
                chat.select(chat.active, chat.messages[1].id)
                assertTrue(chat.buildPrompt(input = "继续").any { it.text == "末班船去灯塔" })
                val retry = chat.buildPrompt(chat.messages.take(1), "")
                assertEquals(captured.first().map { it.role to it.text }, retry.map { it.role to it.text })
                assertEquals("消息 1", retry.single { it.purpose == PromptPurpose.Turn }.source)
            }
        }
    }

    @Test
    fun tideCardMatchesOriginalMessagesAndRoundTripsThroughStandaloneJson() {
        val file = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { it.resolve("app/shared/test@jvm/fixtures/m4-compatibility.json") }.first { it.isFile }
        val draft = readCharacterCard(file.readBytes())
        val book = draft.book!!
        val path = listOf(ChatMessage(1, 0, false, draft.role.greeting(1, "小雨")))
        val scripts = listOf(RegexScript(find = "渡口", replace = "街角", targets = listOf(1)))
        for (source in listOf(book, importBook(book.exportJson()))) {
            val parts = PromptPlan(draft.role, null, path, "渡口 fog airport /east/west", listOf(source), scripts = scripts).compose().parts
            assertEquals(listOf("航线甲", "航线乙", "字面路径", "正则", "常驻"),
                parts.filter { it.purpose == PromptPurpose.WorldBook }.map { it.source.substringAfterLast(" · ") })
            assertEquals("街角 fog airport /east/west", parts.last().text)
        }
    }

    @Test
    fun promptFilteringReusesOnlyMatchingRulesAndExpandsCapturedMacrosAgain() {
        val message = ChatMessage(1, 0, false, "渡口（旁白）")
        val rule = RegexScript(find = "（旁白）", minDepth = 1)
        val input = PromptInput(scripts = listOf(rule))
        val filtered = input.promptText(message, 1)
        assertEquals("渡口", filtered)
        assertSame(filtered, input.copy().promptText(message, 2))
        assertEquals(message.text, input.promptText(message, 0))
        assertEquals("渡口！", input.copy(scripts = listOf(rule.copy(replace = "！"))).promptText(message, 1))

        val dynamic = ChatMessage(2, 1, false, "称呼：{{char}}")
        val names = PromptInput(role = Role.Nan, scripts = listOf(RegexScript(find = "称呼：(.+)", replace = "$1")))
        assertEquals(Role.Nan.title, names.promptText(dynamic, 0))
        assertEquals(Role.Assistant.title, names.copy(role = Role.Assistant).promptText(dynamic, 0))
    }

    @Test
    fun filteredMessagesRespectAppliedUpdatesOnEachBranch() {
        val message = ChatMessage(1, 0, false, "正文（旁白）更新")
        val input = PromptInput(scripts = listOf(RegexScript(find = "（旁白）")))
        val frames = TavernFrames(applied = mapOf(message.variableKey to listOf("更新")))
        val applied = TavernStory(listOf(message), frames = frames)
        assertEquals("正文", input.copy(story = applied).promptText(message, 0))
        assertEquals("正文更新", input.copy(story = TavernStory(listOf(message))).promptText(message, 0))
    }

    @Test
    fun depthLimitsAndDisabledGroupsDoNotConsumeBudgetOrTriggerRecursion() {
        val rule = RegexScript(find = "x", replace = "y", minDepth = 1, maxDepth = 1, targets = listOf(1, 2))
        val hidden = WorldEntry("隐藏", "灯塔", constant = true, position = BookPosition.BeforeCharacter)
        val other = WorldEntry("航线", "海港", listOf("灯塔"))
        val visible = WorldEntry("常驻", "码头", constant = true)
        val settings = PromptSettings().let { initial -> initial.copy(blocks = initial.blocks.map {
            if (it.type == BlockType.BeforeCharacter) it.copy(enabled = false) else it
        }) }
        val path = listOf(ChatMessage(1, 0, true, "x"), ChatMessage(2, 1, false, "x"))
        val result = PromptPlan(Role.Nan, null, path, "x", listOf(WorldBook("a", "书", listOf(hidden, visible, other))),
            settings, scripts = listOf(rule), scan = ScanOptions(recursion = 2, budget = 6)).compose()
        assertEquals(listOf("码头"), result.parts.filter { it.purpose == PromptPurpose.WorldBook }.map { it.text })
        assertEquals(listOf("x", "y", "x"), result.parts.filter { it.dialogue }.map { it.text })
    }

    @Test
    fun flatPresetAndEmbeddedBinding() {
        val flat = importPreset("""{"main_prompt":"{{char}}","jailbreak_prompt":"收尾"}""").defaults
        val parts = PromptPlan(Role.Nan, null, emptyList(), "早", emptyList(), flat).compose().parts
        assertEquals("南星", parts.first().text)
        assertEquals(listOf("早", "收尾"), parts.takeLast(2).map { it.text })
        val settings = importPreset("""{"prompts":[{"identifier":"SPresetSettings",
            "content":"{\"RegexBinding\":{\"regexes\":[{\"findRegex\":\"早\",\"replaceString\":\"早上好\",\"placement\":[1]}]}}"}]}""").defaults
        assertEquals("早上好", PromptPlan(Role.Nan, null, emptyList(), "早", emptyList(), settings).compose().parts.last().text)
        assertEquals(1, settings.scripts.size)
    }

    @Test
    fun pluginRulesStayLocal() = runBlocking {
        val plugin = sample("harbor-map").copy(script = """
            host.onCompose(() => ({base:"empty",
                regex_scripts:[{findRegex:"/dock/gi", replaceString:"码头", placement:[1,5]}],
                components:[{type:"worldBook", title:"地名", entries:[
                  {title:"东岸",keys:["/dock/i"],text:"dock 在东岸"}]}]}))
        """.trimIndent())
        val result = plugin.composeRequest("standalone", "Dock").compose()
        assertEquals(listOf("码头 在东岸", "码头"), result.parts.map { it.text })
    }

    @Test
    fun previouslyBlockedRulesUpgradeWithoutRevertingManualChanges() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","first_mes":"出发","character_book":{"entries":[
            {"keys":["/port/i"],"content":"航线"},{"keys":["port"],"content":"灯塔","extensions":{"match_whole_words":true}},
            {"keys":["port"],"content":"手动停用"}]}}""".encodeToByteArray())
        val book = card.book!!
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            state.current.draft = "待发送"
            assertTrue(state.saveBook(book.copy(entries = listOf(
                book.entries.first().copy(enabled = false, unsupported = "暂不支持正则匹配", text = "新航线"),
                book.entries[1].copy(originalRule = "暂不支持整词匹配", rules = EntryRules()),
                book.entries[2].copy(enabled = false)
            ))))
        }
        BundledSQLiteDriver().open(path).use {
            it.execSQL("DROP TABLE book_rules")
            it.execSQL("PRAGMA user_version = 12")
        }
        reopen(path) { state ->
            val entries = state.library.worldBooks.getValue(book.id).entries
            assertTrue(entries.first().enabled)
            assertFalse(entries[1].rules.whole)
            assertFalse(entries[2].enabled)
            assertEquals(listOf("新航线", "灯塔"), state.current.buildPrompt(input = "AIRPORT")
                .filter { it.purpose == PromptPurpose.WorldBook }.map { it.text })
        }
    }

    @Test
    fun probabilityGroupsAndCyclesAreStable() {
        val common = WorldEntry("码头", "港", keys = listOf("船"), rules = EntryRules(group = "路线"))
        val book = WorldBook("a", "海", listOf(
            common.copy(text = "西", rules = common.rules.copy(weight = 0)),
            common, WorldEntry("桥", "船", keys = listOf("港")),
            common.copy(text = "关闭", rules = EntryRules(probability = 0.0)),
            common.copy(text = "偶尔", rules = EntryRules(probability = 50.0))
        ))
        val plan = PromptPlan(Role.Lan, null, emptyList(), "船", listOf(book), scan = ScanOptions(recursion = 4))
        val result = plan.compose()
        assertEquals(result, plan.compose())
        assertEquals(listOf("港", "船"), result.parts.filter { it.purpose == PromptPurpose.WorldBook && it.text != "偶尔" }.map { it.text })
    }
}
