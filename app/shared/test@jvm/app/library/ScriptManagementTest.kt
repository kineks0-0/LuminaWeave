package io.github.kineks0_0.luminaweave.app.library

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.library.StoredList
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.scripts
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import io.github.kineks0_0.luminaweave.domain.regex.ScriptOwner
import io.github.kineks0_0.luminaweave.domain.regex.ScriptSource
import kotlin.test.*

class ScriptManagementTest {
    @Test
    fun unsupportedRulesKeepTheirSwitchAndIdentifyTheCause() {
        val draft = readCharacterCard("""{"name":"灯塔","description":"海边","extensions":{"regex_scripts":[
            {"findRegex":"/海/gx","placement":[1]},{"findRegex":"岛","placement":[99],"disabled":true}
        ]}}""".encodeToByteArray())
        val rules = draft.role.scripts
        assertEquals(listOf(true, false), rules.map { it.enabled })
        assertContains(assertNotNull(rules.first().error), "x")
        assertContains(assertNotNull(rules.last().error), "99")
        assertEquals(rules, rules.scriptsJson().scripts())
    }

    @Test
    fun substitutionOnlyDefersChecksForDynamicPatterns() {
        for (mode in 1..2) {
            fun error(find: String) = RegexScript(find = find, substitute = mode).error
            assertContains(assertNotNull(error("/海/gx")), "x")
            assertContains(assertNotNull(error("/{{user}}/gx")), "x")
            assertNotNull(error("/(/g"))
            assertNull(error("/{{user}}/g"))
        }
    }

    private val rule = RegexScript(id = "dock", name = "码头", find = "渡口", replace = "码头")

    @Test
    fun wildcardCaptureKeepsMatchesBeforeAnUnfinishedTail() {
        val tail = "未完\n".repeat(1000)
        val text = "甲\n[结束]乙[结束]$tail"
        val lazy = RegexScript(find = """/([\s\S]*?)\[结束\]/g""", replace = "<$1>")
        assertEquals("<甲\n><乙>$tail", lazy.transform(text))
        assertEquals("<甲\n>乙[结束]$tail", lazy.copy(find = """/([\s\S]*?)\[结束\]/""").transform(text))
        val greedy = lazy.copy(find = """([\s\S]*)\[结束\]([\s\S]*)""", replace = "$2<$1>")
        assertEquals("$tail<甲\n[结束]乙>", greedy.transform(text))
        assertEquals(tail, greedy.transform(tail))
    }

    @Test
    fun wildcardCapturePreservesSearchAndZeroLengthMatches() {
        fun apply(pattern: String, text: String) = RegexScript(find = pattern, replace = "#").transform(text)
        assertEquals("前#", apply("""([\s\S]*)\1!""", "前甲甲!"))
        assertEquals("前#", apply("""([\s\S]*)X|Y""", "前Y"))
        assertEquals("前#", apply("""([\s\S]*){0}X""", "前X"))
        assertEquals("#甲#乙#", apply("""([\s\S]*?)(?=)""", "甲乙"))
    }

    @Test
    fun variableLengthLookbehindSkipsCodeAndKeepsCaptures() {
        val script = RegexScript(find = """/^(?<!<code>\n(?:(?!</code>)[^\n]*\n)*)\[(?<tag>[A-Z]+)\]$/gm""",
            replace = "$<tag>-$1")
        assertNull(script.error)
        val body = "<code>\n\"line\\end\"\n[CODE]\n</code>\n[OK]"
        assertEquals(body.replace("[OK]", "OK-OK"), script.transform(body))
    }

    private val lan = ScriptOwner(ScriptSource.Character, Role.Lan.id)

    @Test
    fun firstRoleRuleKeepsLinksAndUpdatesOpenChats() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            val links = state.library.books.map { it.first.id to it.second }
            state.show(Role.Lan)
            state.updateScripts(listOf(rule), lan)
            val role = state.library.role(lan.id)
            assertEquals(listOf(rule), role.scripts)
            assertEquals(role, state.roleDetail)
            assertEquals(role, state.library.pinned.single())
            assertEquals(links, state.library.books.map { it.first.id to it.second })
            assertEquals(listOf("port", "guild"), state.library.books.filter { it.first == role }.map { it.second })
            assertSame(chat, state.current)
            assertTrue(chat.scripts.isEmpty())
            val related = state.chats.filter { it.role.id == lan.id }
            assertEquals(2, related.size)
            for (other in related) assertEquals(listOf(rule), other.scripts)
        }
        reopen(path) { state ->
            val role = state.library.role(lan.id)
            val scripts = assertIs<StoredList<RegexScript>>(role.scripts)
            assertFalse(scripts.parsed)
            assertEquals(listOf(rule), role.scripts)
            assertTrue(scripts.parsed)
            state.editCharacter(role)
            assertEquals(listOf("port", "guild"), state.characterDraft?.bookIds)
        }
    }

    @Test
    fun removingTheLastImportedRuleDoesNotRestoreItFromTheCard() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"潮汐","description":"信使","extensions":{"regex_scripts":[
            {"id":"dock","scriptName":"码头","findRegex":"渡口","placement":[2]}
        ]}}""".encodeToByteArray())
        val owner = ScriptOwner(ScriptSource.Character, card.role.id)
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            assertEquals("码头", state.current.scripts.single().name)
            state.updateScripts(emptyList(), owner)
            assertTrue(state.current.scripts.isEmpty())
        }
        reopen(path) { state ->
            assertTrue(state.current.role.scripts.isEmpty())
            assertEquals(card.role.originalJson, state.current.role.originalJson)
        }
    }

    @Test
    fun editingAnInactivePresetKeepsItsSettingsAndCurrentSelection() = withDatabase { path ->
        val preset = PromptPreset.Light
        val owner = ScriptOwner(ScriptSource.Preset, preset.id)
        reopen(path) { state ->
            state.updatePreset(preset, preset.defaults.copy(historyLimit = 17))
            state.updateScripts(listOf(rule), owner)
            assertEquals(PromptPreset.Standard, state.current.preset)
            assertEquals(PromptPreset.Standard, state.library.preset(0))
            assertTrue(state.current.scripts.isEmpty())
            state.selectPreset(preset)
            assertEquals(listOf(rule), state.current.scripts)
            state.updateScripts(emptyList(), owner)
        }
        reopen(path) { state ->
            assertEquals(17, state.library.settingsFor(preset).historyLimit)
            assertEquals(emptyList(), state.library.settingsFor(preset).scriptOverrides)
        }
    }

    @Test
    fun chatSwitchesSaveToTheirSourceUnlessLocal() = withDatabase { path ->
        val preset = ScriptOwner(ScriptSource.Preset, PromptPreset.Standard.id)
        reopen(path) { state ->
            state.updateScripts(listOf(rule.copy(name = "全局")))
            state.updateScripts(listOf(rule.copy(name = "预设")), preset)
            state.updateScripts(listOf(rule), lan)
            val chats = state.chats.filter { it.role.id == lan.id }
            state.open(chats.first())
            fun toggle(owner: ScriptOwner, local: Boolean = false) {
                val group = state.current.scriptGroups.single { it.owner == owner }
                state.setScriptEnabled(group, group.rules.single(), false, local)
            }
            toggle(lan, local = true)
            val edited = rule.copy(replace = "港口")
            state.updateScripts(listOf(edited), lan)
            assertEquals(listOf("全局", "预设"), state.current.scripts.map { it.name })
            assertEquals(edited, chats.last().scripts.last())
            state.open(chats.last())
            toggle(preset)
            assertEquals(listOf("全局"), chats.first().scripts.map { it.name })
            assertEquals(listOf("全局", "码头"), state.current.scripts.map { it.name })
            toggle(ScriptOwner.Global)
            assertEquals(listOf(edited), state.current.scripts)
            toggle(lan)
            assertTrue(state.current.scripts.isEmpty())
        }
        reopen(path) { state ->
            assertTrue(state.current.scripts.isEmpty())
            assertFalse(state.library.globalScripts.single().enabled)
            assertFalse(state.library.settingsFor(PromptPreset.Standard).scripts.single().enabled)
            assertFalse(state.library.role(lan.id).scripts.single().enabled)
            assertTrue(state.chats.all { it.scriptOverrides.isEmpty() })
        }
    }
}
