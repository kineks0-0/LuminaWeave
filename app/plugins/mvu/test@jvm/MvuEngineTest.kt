package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class MvuEngineTest {
    private fun message(id: Int, body: String) = VariableMessage(id, 0, "<UpdateVariable>$body</UpdateVariable>")

    @Test
    fun commentsAreIgnoredAndInvalidCommandsRejectTheWholeBlock() = runBlocking {
        val messages = listOf(
            message(1, "// _.add('p', 10)\n_.add('p', 2); // _.add('p', 8)"),
            message(2, "_.add('p', 10); _.unknown('p', 2);"),
            message(3, "_.add('p', 10); _.set('p',"),
            message(4, "/* _.add('p', 8) */ _.set('url', 'https://example.org');")
        )
        val frames = MvuPlugin.engine(null).replay(VariableInput(listOf("p: 1\nurl: ''"), "", "", messages))
        assertEquals(setOf(1, 4), frames.applied.keys)
        assertEquals(JsonPrimitive(3), frames.changes.getValue(4)["p"])
        assertEquals(JsonPrimitive("https://example.org"), frames.changes.getValue(4)["url"])
    }

    @Test
    fun appliesOnlyCompletedAssistantBlocksAtomically() = runBlocking {
        val messages = listOf(
            message(1, """[{"op":"delta","path":"/power","value":-2}]"""),
            message(2, """<Analysis>ignore</Analysis><JSONPatch>[
                {"op":"insert","path":"/bag/-","value":"c"},
                {"op":"move","from":"/bag/1","to":"/bag/0"}]</JSONPatch>"""),
            message(3, "_.set('power', 8, 7); _.add('port', 2); _.remove('bag', 1); _.insert('bag', 'd');"),
            message(4, """[{"op":"delta","path":"/power","value":10},{"op":"remove","path":"/missing"}]"""),
            message(5, "_.add('power', 3)").copy(fromUser = true),
            message(6, "_.add('power', 3)").copy(stopped = true),
            message(7, "_.add('power', 4"),
            VariableMessage(8, 0, "<UpdateVariable>_.add('power', 4)")
        )
        val input = VariableInput(listOf("power: 10\nbag: [a, b]\nport: [1, distance]"), "我", "船长", messages)
        val result = MvuPlugin.engine(null).replay(input)
        assertEquals(setOf(1, 2, 3), result.changes.keys)
        assertEquals(messages.take(3).associate { it.id to listOf(it.text) }, result.applied)
        assertEquals("""{"power":7,"bag":["b","c","d"],"port":[3,"distance"]}""", result.changes[3].toString())
    }

    @Test
    fun openingReplacesBookAndEscapedPointersPreserveDescriptions() = runBlocking {
        val opening = VariableMessage(1, 0, """<initvar>
            玩家: "{{user}}"
            <char>: {a/b~c: [3, 剩余]}
            天气: no
            </initvar>""".trimIndent())
        val first = message(2, """<JSON_Patch>[
            {"op":"delta","path":"/向导/a~1b~0c","value":2},
            {"op":"copy","from":"/向导/a~1b~0c/0","path":"/分数"},
            {"op":"test","path":"/分数","value":5}]</JSON_Patch>""")
        val input = VariableInput(listOf("power: 99"), "我\"的", "向导", listOf(opening, first))
        val state = MvuPlugin.engine(null).replay(input)
        assertEquals("""{"玩家":"我\"的","向导":{"a/b~c":[5,"剩余"]},"天气":"no","分数":5}""", state.changes[2].toString())
    }

    @Test
    fun replayReusesMatchingInputsOnlyAndManualEditsReplaceTheFloor() = runBlocking {
        val entries = mutableMapOf<Triple<String, String, Int?>, String>()
        var writes = 0
        var reads = 0
        val cache = object : PluginCache {
            override suspend fun read(id: String, input: String, messageId: Int?): String? {
                reads++
                return entries[Triple(id, input, messageId)]
            }
            override suspend fun write(id: String, input: String, content: String, messageId: Int?) {
                entries[Triple(id, input, messageId)] = content
                writes++
            }
        }
        val start = listOf("p: 2")
        val first = message(1, "_.add('p', 2)")
        val last = message(3, "_.add('p', 4)")
        val input = VariableInput(start, "", "", listOf(first, last))
        val engine = MvuPlugin.engine(cache)
        val frames = engine.replay(input)
        assertEquals("""{"p":8}""", frames.changes[3].toString())
        assertEquals(frames, engine.replay(input.copy(messages = input.messages + VariableMessage(4, 0, "继续"))))
        assertEquals(2, reads)
        assertEquals(frames, MvuPlugin.engine(cache).replay(input))
        assertEquals(2, writes)
        assertEquals("""{"p":4}""", engine.replay(input.copy(messages = listOf(first))).changes[1].toString())
        val edited = first.copy(override = buildJsonObject { put("p", 10) })
        assertEquals("""{"p":14}""", engine.replay(input.copy(messages = listOf(edited, last))).changes[3].toString())
        assertEquals(3, writes)
        assertEquals(frames, engine.replay(input))
        assertEquals(6, reads)
    }

    @Test
    fun sameRevisionCanHaveDifferentExpandedCommands() = runBlocking {
        val update = message(1, "_.add('p', {{getvar::amount}})")
        val input = VariableInput(listOf("p: 1"), "", "", listOf(update))
        val engine = MvuPlugin.engine(null)
        for (amount in 1..2) {
            val result = engine.replay(input.copy(expand = { text, _ -> text.replace("{{getvar::amount}}", amount.toString()) }))
            assertEquals(JsonPrimitive(1 + amount), result.changes[1]?.get("p"))
            assertEquals(listOf(update.text), result.applied[1])
        }
    }
}
