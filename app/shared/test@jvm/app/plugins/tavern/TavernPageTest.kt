package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernVueUrl
import io.github.kineks0_0.luminaweave.domain.plugin.web.localTavernPage
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebDependency
import io.github.kineks0_0.luminaweave.data.local.plugin.readPluginArchive
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernPageTest {
    private val bundled = runBlocking { readTavernFrontend() }
    private fun tavernPages(text: String) = runBlocking { bundled.tavernPages(text, "测试") }

    @Test
    fun inlineTemplatesKeepPageBoundariesAndVueMappings() {
        val html = """<div><script>const template = '</div>';</script><style>p:before{content:"<div>"}</style>
            <script type="importmap">{"imports":{"vue":"https://unpkg.com/vue@3/dist/vue.esm-browser.js"}}</script>
            <script type="module">import {createApp} from 'vue'</script></div>"""
        val text = "出发。🌙" + html + "到港。"
        val page = tavernPages(text).single()
        assertEquals(html, text.substring(page.range))
        assertEquals(html.replace("https://unpkg.com/vue@3/dist/vue.esm-browser.js", TavernVueUrl), page.html.localTavernPage(setOf(WebDependency.Vue)))
        val older = html.replace("vue@3", "vue@2")
        assertEquals(older, older.localTavernPage(setOf(WebDependency.Vue)))
        val bare = """<script type="module">import('vue')</script>"""
        assertEquals(bare.replace("'vue'", "'$TavernVueUrl'"), bare.localTavernPage(setOf(WebDependency.Vue)))
    }

    @Test
    fun webModulesRespectImportsAndDependencySwitches() {
        val html = """<p>import 'lodash'</p>
            <script type="importmap">{"imports":{"zod":"./custom/zod","util":"https://esm.sh/lodash-es@4.17.21"}}</script>
            <script type="module">import {z} from 'zod'; import $ from 'jquery'; import('json5')</script>"""
        val result = html.localTavernPage(setOf(WebDependency.JQuery, WebDependency.Lodash, WebDependency.Zod))
        assertTrue("https://scripts.lumina.invalid/esm/lodash-es" in result)
        assertTrue("from 'https://scripts.lumina.invalid/esm/jquery'" in result)
        assertTrue("./custom/zod" in result && "from 'zod'" in result && "import('json5')" in result && "<p>import 'lodash'</p>" in result)
        assertEquals(html, html.localTavernPage(emptySet()))
    }

    private val legacy = JsonObject(Json.parseToJsonElement(bundled.manifest).jsonObject - "renderNodes")
    private val pageOnly = bundled.copy(manifest = legacy.toString(), script = """
        host.onTavernPages(text => {
            const start = text.indexOf('<div>')
            return [{start, end: text.indexOf('</div>') + 6, html: '<div>新版</div>'}]
        })
    """.trimIndent())

    @Test
    fun updatePersistsAndRestoringBuiltInKeepsGlobalSwitch() = withDatabase { path ->
        val sample = "<div>船票</div>"
        val update = pageOnly
        reopen(path) { state ->
            val chat = state.current
            state.plugins.enableTavern(true)
            state.plugins.install(update)
            assertFails { state.plugins.install(update.copy(script = "host.onTavernPages(() => [])")) }
            assertEquals("<div>新版</div>", chat.tavernFrontend!!.tavernPages(sample, "测试").single().html)
        }
        reopen(path) { state ->
            assertEquals(update, state.current.tavernFrontend)
            state.plugins.restoreFrontend()
            assertEquals(bundled, state.current.tavernFrontend)
        }
        reopen(path) { state ->
            assertEquals(bundled, state.current.tavernFrontend)
            assertTrue(state.current.tavernEnabled)
            assertFalse(state.plugins.frontendUpdated)
        }
    }

    @Test
    fun legacyPageAdapterKeepsTheBundledVariableEngine() = withDatabase { path ->
        val adapter = pageOnly
        reopen(path) { state ->
            state.plugins.enableTavern(true)
            state.plugins.install(adapter)
            assertEquals(adapter, state.plugins.frontend)
            assertEquals(bundled, state.plugins.tavernEngine)
        }
    }

    @Test
    fun migrateMixedChatSwitchesOnceAndKeepOtherPluginsLocal() = withDatabase { path ->
        reopen(path) { state -> assertTrue(state.chats.all { it.tavernEnabled }) }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("PRAGMA user_version = 13")
            db.execSQL("INSERT INTO chat_plugin VALUES(1, '${TavernCompatibility.id}', 0), (2, '${TavernCompatibility.id}', 1), (1, 'other', 1)")
        }
        reopen(path) { state ->
            assertTrue(state.chats.all { it.tavernEnabled })
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.prepare("SELECT enabled FROM preference WHERE name='tavernEnabled'").use { rows ->
                assertTrue(rows.step())
                assertEquals(1, rows.getInt(0))
            }
        }
        reopen(path) { state ->
            state.plugins.enableTavern(false)
            assertTrue(state.chats.none { it.tavernEnabled })
        }
        reopen(path) { state -> assertFalse(state.plugins.tavernEnabled) }
        BundledSQLiteDriver().open(path).use { db ->
            db.prepare("SELECT plugin FROM chat_plugin").use { rows ->
                assertTrue(rows.step())
                assertEquals("other", rows.getText(0))
                assertFalse(rows.step())
            }
        }
    }

    @Test
    fun globalTavernAndWebPreferencesSurviveRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.inlinePages)
            assertFalse(state.restrictTavernNetwork)
            assertTrue(state.plugins.tavernHelper)
            state.plugins.enableTavernHelper(false)
            state.changeTavernNetworkRestriction(true)
            assertEquals(64..460, state.pageHeight)
            state.changePageHeight(120..320)
            state.changePageHeight(400..200)
            assertEquals(120..320, state.pageHeight)
            state.plugins.enableTavern(true)
        }
        reopen(path) { state ->
            assertTrue(state.inlinePages)
            assertTrue(state.restrictTavernNetwork)
            assertFalse(state.plugins.tavernHelper)
            state.changeTavernNetworkRestriction(false)
            assertEquals(120..320, state.pageHeight)
            assertTrue(state.current.tavernEnabled)
            assertTrue(state.chats.all { it.tavernEnabled })
            state.changeInlinePages(false)
        }
        reopen(path) { state ->
            assertFalse(state.inlinePages)
            assertFalse(state.restrictTavernNetwork)
            assertEquals(120..320, state.pageHeight)
        }
    }

    @Test
    fun keepsProseAndOtherCodeOutsidePages() {
        val code = "```js\nconst tip = '<div>示例</div>';\n```"
        val raw = "<style>div{color:red}</style><div>状态</div><script>show()</script>"
        val text = "开头\r\n```HTML\r\n<p>船票</p>\r\n```\r\n$code\n上岸。$raw 继续。\n```\n<details>地图</details>\n```"
        val pages = tavernPages(text)
        assertEquals(listOf("<p>船票</p>", raw, "<details>地图</details>"), pages.map { it.html })
        val prose = pages.asReversed().fold(text) { value, page -> value.removeRange(page.range) }
        assertEquals("开头\r\n\r\n$code\n上岸。 继续。\n", prose)
        assertTrue(tavernPages("普通<think>想法</think>\n```html\n<main>未结束</main>").isEmpty())
    }

    @Test
    fun inlineAndEscapedHtmlKeepOriginalOffsetsAndScriptEscapes() {
        val body = """<!DOCTYPE html> <html lang="zh-CN"> <head> <meta charset="UTF-8"> </head> <body>船票</body> </html>"""
        val escaped = body.replace("<", "\\<")
        for (mark in listOf("```", "\\`\\`\\`")) for (sep in listOf(" ", "\n")) {
            val text = "出发\n${mark}html$sep$escaped$sep$mark\n抵达"
            val page = tavernPages(text).single()
            assertEquals(body, page.html)
            assertEquals("出发\n\n抵达", text.removeRange(page.range))
        }
        val script = """<script>const r = /\<tag/g; const s = "\\<foo>";</script><style>p:before{content:"\<a"}</style>"""
        val inline = "抵达。🌙 ```html $body ```"
        val page = tavernPages(inline).single()
        assertEquals("抵达。🌙 ", inline.removeRange(page.range))
        assertEquals(body, page.html)
        assertTrue(tavernPages("示例 ```js $body ```").isEmpty())
        assertEquals(script, tavernPages("```html $script ```").single().html)
        assertEquals(body, tavernPages("```html $body ```").single().html)
        assertTrue(tavernPages("```js $body ```").isEmpty())
        assertTrue(tavernPages("\\`\\`\\`html $escaped").isEmpty())
    }

    @Test
    fun escapedFenceOnItsOwnLinesIncludesTheWholeDocument() {
        val source = """\`\`\`html
\<!DOCTYPE html>
....
\</html>
\`\`\`"""
        val page = tavernPages(source).single()
        assertEquals(source.indices, page.range)
        assertEquals("<!DOCTYPE html>\n....\n</html>", page.html)
    }

    @Test
    fun separatesRawPanelsWithoutSplittingNestedContent() {
        val panel = "<style>div{color:blue}</style>\n<div><div>票号</div> 甲板</div><script>show()</script>"
        val document = "<!DOCTYPE html><html><body>手记</body></html>"
        val text = "出发。$panel\n远处传来汽笛声。\n$document\n天亮了。"
        val pages = tavernPages(text)
        assertEquals(listOf(panel, document), pages.map { it.html })
        assertSame(assertNotNull(pages.first().helper), pages.last().helper)
        assertEquals("远处传来汽笛声。", text.substring(pages.first().range.last + 1, pages.last().range.first).trim())
    }

    @Test
    fun pageAdaptersCanSupplyIndependentHelpers() = runBlocking {
        val adapter = bundled.copy(script = """
            host.onTavernPages(() => [
                {start: 0, end: 1, html: "<div>A</div>", helper: "left"},
                {start: 1, end: 2, html: "<div>B</div>"},
                {start: 2, end: 3, html: "<div>C</div>", helper: "right"}
            ])
        """)
        assertEquals(listOf("left", null, "right"), adapter.tavernPages("ABC", "测试").map { it.helper })
    }

    @Test
    fun regexKeepsBothBookSelectorsAndSubstitutesCaptures() {
        val js = """const $ = q => document.querySelector(q);
            const $$ = q => document.querySelectorAll(q);
            $$('.tab').forEach(t => t.textContent = '$1');
        """.trimIndent()
        val rule = RegexScript(find = "(正文)/(人物)", replace = "$$<script>$js</script><div>$2</div>$$",
            markdownOnly = true)
        val text = rule.transform("正文/人物")
        val expected = "<script>${js.replace("$1", "正文")}</script><div>人物</div>"
        assertEquals("$" + expected + "$", text)
        assertEquals(expected, tavernPages(text).single().html)
    }

    @Test
    fun greetingUsesStoryAndDisplayRulesWithoutRewritingHistory() = runBlocking {
        val file = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { it.resolve("samples/tavern-page.json") }.first { it.isFile }
        val state = AppState(false)
        state.plugins.enableTavern(true)
        assertTrue(state.saveCharacter(readCharacterCard(file.readBytes()), true))
        val chat = state.current
        assertTrue(chat.tavernEnabled)
        val message = chat.messages.first()
        val page = tavernPages(chat.displayText(message, 0)).single()
        assertContains(page.html, "第 1 天 · 夜航船票")
        assertContains(message.text, "{{getvar::航程}}")
        chat.selectOpening(chat.openings.last())
        val plain = chat.messages.first()
        assertTrue(tavernPages(chat.displayText(plain, 0)).isEmpty())
        state.updateScripts(listOf(RegexScript(name = "天气", find = "雾散了", replace = "<div>晴天</div>",
            targets = listOf(2), markdownOnly = true)))
        assertEquals("<div>晴天</div>", tavernPages(chat.displayText(plain, 0)).single().html)
        assertEquals("雾散了。你想去哪儿？", plain.text)
        assertTrue(chat.buildPrompt(input = "出发").any { plain.text in it.text })
        state.plugins.enableTavern(false)
        assertFalse(chat.tavernEnabled)
    }

    @Test
    fun multiModuleArchiveMatchesBundledAndRejectsMismatchedFiles() {
        val dir = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { it.resolve("shared/composeResources/files/plugins/luminaweave.tavern") }.first { it.isDirectory }
        fun zipFiles(names: List<String>, extra: Map<String, String> = emptyMap()): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                for (name in names) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(dir.resolve(name).readBytes())
                }
                for ((name, body) in extra) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(body.encodeToByteArray())
                }
            }
            return out.toByteArray()
        }
        val names = listOf("manifest.json") + bundled.scripts
        assertEquals(bundled, readPluginArchive(zipFiles(names)))
        assertFails { readPluginArchive(zipFiles(names - "mvu.js")) }
        assertFails { readPluginArchive(zipFiles(names, mapOf("extra.js" to "void 0"))) }
    }
}
