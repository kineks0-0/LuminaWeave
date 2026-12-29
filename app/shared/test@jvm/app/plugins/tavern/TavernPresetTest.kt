package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.exchange.unsupportedMarkers
import io.github.kineks0_0.luminaweave.data.local.exchange.exportPreset
import io.github.kineks0_0.luminaweave.data.local.exchange.importPreset
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernPresetTest {
    @Test
    fun importUsesFileNameWhenPresetNameIsMissingOrBlank() {
        val file = "夜航 v1.2.json"
        val raw = """{"main_prompt":"出海"}"""
        assertEquals("夜航 v1.2", importPreset(raw, file).title)
        assertEquals("夜航 v1.2", importPreset("""{"name":"  ","main_prompt":"出海"}""", file).title)
        assertEquals("航线", importPreset("""{"name":" 航线 ","main_prompt":"出海"}""", file).title)
        assertEquals("酒馆预设", importPreset(raw).title)
    }

    @Test
    fun reorderingKeepsUnsupportedMarkersAndTheirSwitches() {
        val raw = """{"prompts":[{"identifier":"a","content":"早"},{"identifier":"b","content":"晚"},
            {"identifier":"unknown","marker":true,"name":"扩展","content":"禁止注入"},
            {"identifier":"off","marker":true}],
            "prompt_order":[{"character_id":100001,"order":[{"identifier":"a"},{"identifier":"unknown"},
            {"identifier":"off","enabled":false},{"identifier":"b"}]}]}"""
        val settings = importPreset(raw).defaults
        assertEquals(listOf(true, false), unsupportedMarkers(raw).map { it.enabled })
        assertTrue(settings.blocks.none { it.text == "禁止注入" })
        val exported = settings.copy(blocks = settings.blocks.reversed()).exportPreset("新顺序")
        assertEquals(unsupportedMarkers(raw), unsupportedMarkers(exported))

        val implicit = """{"prompts":[{"identifier":"custom","marker":true,"enabled":false,"content":"自定义标记原文"}]}"""
        val roundTrip = importPreset(implicit).defaults.exportPreset("默认顺序")
        assertEquals(unsupportedMarkers(implicit), unsupportedMarkers(roundTrip))
        assertEquals(1, Regex("自定义标记原文").findAll(roundTrip).count())
    }


    private val rule = """{"findRegex":"港","replaceString":"港口","placement":[1]}"""

    @Test
    fun editingRulesKeepsTextBetweenCharacterMarkers() {
        val keys = listOf("charDescription", "charPersonality", "note", "scenario")
        val order = keys.joinToString { """{"identifier":"$it","enabled":true}""" }
        val preset = importPreset("""{"prompts":[$order],"prompt_order":[{"character_id":100001,"order":[$order]}],
            "extensions":{"regexScripts":[$rule]}}""")
        val edited = preset.defaults.copy(scriptOverrides = emptyList())
        val json = edited.exportPreset("测试")
        val group = Json.parseToJsonElement(json).jsonObject.getValue("prompt_order").jsonArray.single().jsonObject
        assertEquals(keys, group.getValue("order").jsonArray.map { it.jsonObject.getValue("identifier").jsonPrimitive.content })
        assertTrue(importPreset(json).defaults.scripts.isEmpty())
    }

    @Test
    fun copySwitchRestartAndShareOnlyThePresetsRules() = withDatabase { path ->
        val source = """{"name":"航线","temperature":0.8,"prompts":[
            {"identifier":"guide","name":"指南","role":"assistant","content":"夜航","injection_position":1,"injection_depth":2}],
            "prompt_order":[{"character_id":42,"order":[]},{"character_id":100001,"order":[{"identifier":"guide"}]}],
            "extensions":{"other":{"version":2},"regex_scripts":[$rule],
                "SPreset":{"RegexBinding":{"scripts":[$rule,{"id":"second","findRegex":"口","replaceString":"湾","placement":[1]}]}}}}"""
        reopen(path) { state ->
            val imported = importPreset(source)
            val original = state.addPreset(imported.title, imported.defaults)
            assertEquals(original, state.library.preset(0))
            val rules = imported.defaults.scripts
            assertEquals(2, rules.size)
            val copy = state.copyPreset(original, "副本")
            assertEquals(copy, state.library.preset(0))
            state.updatePreset(copy, imported.defaults.copy(scriptOverrides = listOf(
                rules.first().copy(replace = "码头"), rules.last().copy(enabled = false))))
            state.selectPreset(original)
            state.current.draft = "港"
            fun turn() = state.current.preview.parts.single { it.purpose == PromptPurpose.Turn }.text
            assertEquals("港湾", turn())
            state.selectPreset(copy)
            assertEquals("码头", turn())
            state.updateScripts(listOf(RegexScript(name = "全局", find = "a", replace = "b")))
        }
        reopen(path) { state ->
            val copy = state.current.preset
            val saved = state.library.settingsFor(copy)
            val group = state.current.scriptGroups.single { it.title == "预设" }
            state.current.scriptOverrides[group.key(saved.scripts.first())] = false
            val json = saved.exportPreset(copy.title)
            val root = Json.parseToJsonElement(json).jsonObject
            assertEquals(JsonPrimitive(0.8), root["temperature"])
            assertEquals(2, root.getValue("prompt_order").jsonArray.size)
            assertEquals(2, root.getValue("extensions").jsonObject.getValue("other").jsonObject["version"]?.jsonPrimitive?.int)
            val restored = importPreset(json)
            assertEquals("副本", restored.title)
            assertEquals(saved.blocks, restored.defaults.blocks)
            assertEquals(saved.scripts, restored.defaults.scripts)
            assertEquals(listOf(true, false), restored.defaults.scripts.map { it.enabled })
        }
    }

    @Test
    fun clearingEmbeddedRulesSurvivesExportAndReimport() {
        val binding = PromptText("绑定正则", """{"RegexBinding":{"regexes":[$rule]}}""", "test:SPresetSettings")
        val original = PromptSettings().copy(unusedTexts = listOf(binding))
        assertEquals(1, original.scripts.size)
        val restored = importPreset(original.exportPreset("预设")).defaults
        assertEquals(original.scripts, restored.scripts)
        assertEquals(original.texts.size, restored.texts.size)
        val cleared = restored.copy(scriptOverrides = emptyList()).exportPreset("无正则")
        assertTrue(importPreset(cleared).defaults.scripts.isEmpty())
    }

    @Test
    fun localLayoutSharedCompressionAndIntentionalRepeatSurviveRoundTrip() {
        val preset = importPreset("""{"main_prompt":"出海","extensions":{"SPreset":{"RegexBinding":{"regexes":[$rule,$rule]}}}}""")
        assertEquals(2, preset.defaults.scripts.size)
        val entry = PromptText("姓名", "{{user}}")
        val settings = PromptSettings(worldBooks = false, historyLimit = 12)
            .attach(entry, PresetModule.Chat, PromptRole.Assistant).attach(entry, PresetModule.Compression, PromptRole.User)
            .copy(scriptOverrides = preset.defaults.scripts, keepRecent = 4)
        val arranged = settings.move(settings.blocks.lastIndex, 1)
        val copy = importPreset(arranged.exportPreset("本地")).defaults
        assertEquals(arranged.blocks, copy.blocks)
        assertEquals(arranged.compression, copy.compression)
        assertEquals(arranged.scripts, copy.scripts)
        assertFalse(copy.worldBooks)
        assertEquals(12, copy.historyLimit)
        assertEquals(4, copy.keepRecent)
    }
}
