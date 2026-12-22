package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.plugin.TavernCompatibility
import io.github.kineks0_0.luminaweave.app.plugins.tavernPages
import io.github.kineks0_0.luminaweave.data.local.readPluginArchive
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class TavernPageTest {
    private val bundled = runBlocking { readTavernFrontend() }
    private fun tavernPages(text: String) = runBlocking { bundled.tavernPages(text, "测试") }

    @Test
    fun updatePersistsAndRestoringBuiltInKeepsGlobalSwitch() = withDatabase { path ->
        val sample = "<div>船票</div>"
        val update = bundled.copy(script = bundled.script.replace("return pages;", "return pages.map(p => ({...p, html: '<div>新版</div>'}));"))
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
        val adapter = bundled.copy(script = bundled.script.substringBefore("if (host.onTavernRuntime)"))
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
        assertEquals("远处传来汽笛声。", text.substring(pages.first().range.last + 1, pages.last().range.first).trim())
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
