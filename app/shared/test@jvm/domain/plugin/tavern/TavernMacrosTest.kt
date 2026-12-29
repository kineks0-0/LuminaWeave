package io.github.kineks0_0.luminaweave.domain.plugin.tavern

import kotlinx.serialization.json.*
import kotlin.test.*

class TavernMacrosTest {
    @Test
    fun typedVariablesPreserveIndentationAndOmitMetadata() {
        val variables = Json.parseToJsonElement("""{"stat_data":{"人物":[{"a.b":"船长","id":"12","${'$'}meta":1}],"visible":true}}""").jsonObject
        fun render(input: String) = expandTavernVariables(input) { variables }
        assertEquals("船长", render("""{{get_message_variable::stat_data.人物[0]["a.b"]}}"""))
        assertEquals("null", render("{{get_chat_variable::missing}}"))
        assertEquals("""{"人物":[{"a.b":"船长","id":"12"}],"visible":true}""", render("{{get_message_variable::stat_data}}"))
        assertEquals("  a.b: 船长\n  id: \"12\"", render("  {{format_message_variable::stat_data.人物[0]}}"))
        assertEquals("a.b: \"船长\"\nid: \"12\"", render("{{format_global_variable_quoted::stat_data.人物[0]}}"))
        assertEquals("character:global:preset", expandTavernVariables(
            "{{get_character_variable::x}}:{{get_global_variable::x}}:{{get_preset_variable::x}}"
        ) { scope -> buildJsonObject { put("x", scope) } })
    }
}
