package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class MvuEngineTest {
    private fun message(id: Int, body: String) = VariableMessage(id, 0, "<UpdateVariable>$body</UpdateVariable>")

    @Test
    fun ignoresCommentsAndKeepsValidCommandsBeforeMalformedCalls() = runBlocking {
        val messages = listOf(
            message(1, "// _.add('p', 10)\n_.add('p', 2); // _.add('p', 8)"),
            message(2, "_.add('p', 10); _.unknown('p', 2);"),
            message(3, "_.add('p', 10); _.set('p',"),
            message(4, "/* _.add('p', 8) */ _.set('url', 'https://example.org');")
        )
        val frames = MvuPlugin.engine(null).replay(VariableInput(listOf("p: 1\nurl: ''"), "", "", messages))
        assertEquals(setOf(1, 2, 3, 4), frames.applied.keys)
        assertEquals(JsonPrimitive(23), frames.changes.getValue(4)["p"])
        assertEquals(JsonPrimitive("https://example.org"), frames.changes.getValue(4)["url"])
    }

    @Test
    fun skipsInvalidOperationsInCompletedAssistantBlocks() = runBlocking {
        val messages = listOf(
            message(1, """<JSONPatch>[{"op":"delta","path":"/power","value":-2}]</JSONPatch>"""),
            message(2, """<Analysis>ignore</Analysis><JSONPatch>[
                {"op":"insert","path":"/bag/-","value":"c"},
                {"op":"move","from":"/bag/1","to":"/bag/0"}]</JSONPatch>"""),
            message(3, "_.set('power', 8, 7); _.add('port', 2); _.remove('bag', 1); _.insert('bag', 'd');"),
            message(4, """<JSONPatch>[
                {"op":"delta","path":"/power","value":10},
                {"op":"remove","path":"/missing"},
                {"op":"delta","path":"/power","value":1}]</JSONPatch>"""),
            message(5, "_.add('power', 3)").copy(fromUser = true),
            message(6, "_.add('power', 3)").copy(stopped = true),
            message(7, "_.add('power', 4"),
            VariableMessage(8, 0, "<UpdateVariable>_.add('power', 4)"),
            message(9, """[{"op":"replace","path":"/missing","value":1}]</JSONPatch>"""),
            message(10, """[{"op":"delta","path":"/power","value":1},{"op":"test","path":"/power","value":0}]""")
        )
        val input = VariableInput(listOf("power: 10\nbag: [a, b, '\$__META_EXTENSIBLE__\$']\nport: [1, distance]"), "我", "船长", messages)
        val result = MvuPlugin.engine(null).replay(input)
        assertEquals(setOf(1, 2, 3, 4), result.changes.keys)
        assertEquals(messages.take(4).associate { it.id to listOf(it.text) }, result.applied)
        assertEquals(JsonPrimitive(18), result.changes.getValue(4)["power"])
        assertEquals("""{"power":7,"bag":["a","c","d"],"port":[3,"distance"]}""", result.changes[3].toString())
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
        assertEquals("""{"玩家":"我\"的","向导":{"a/b~c":[5,"剩余"]},"天气":"no"}""", state.changes[2].toString())
    }

    @Test
    fun nativeSchemaAndExpressionsAcrossMessages() = runBlocking {
        val seed = """
            name: {{user}}
            base: &base
              hp: 10
            copy:
              <<: *base
            bag:
              - ${'$'}arrayMeta: true
                ${'$'}meta: {extensible: true, template: {hp: 50}}
            time: "2026-01-01T00:00:00.000Z"
            number: 0.1
        """.trimIndent()
        val input = VariableInput(listOf(seed), "旅人", "", listOf(
            message(1, "_.remove('name'); _.insert('bag', {name:'Alex'}); _.add('copy.hp', 2 * 3);"),
            message(2, "_.add('time', 60000); _.add('number', 0.2); _.insert('bag', {name:'Bob'});"),
            message(3, "_.add('copy.hp', Math.floor(3.5)); _.add('copy.hp', '3'); _.add('copy.hp',1,9);")
        ))
        val frames = MvuPlugin.engine(null).replay(input)
        val stat = frames.changes.getValue(3)
        assertEquals(JsonPrimitive("旅人"), stat["name"])
        assertEquals(JsonPrimitive(19), stat["copy"]!!.jsonObject["hp"])
        assertEquals(JsonPrimitive(0.3), stat["number"])
        assertEquals(JsonPrimitive("2026-01-01T00:01:00.000Z"), stat["time"])
        assertEquals("""[{"hp":50,"name":"Alex"},{"hp":50,"name":"Bob"}]""", stat["bag"].toString())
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
        val first = message(1, "_.add('p', 2);")
        val last = message(3, "_.add('p', 4);")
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
        val update = message(1, "_.add('p', {{getvar::amount}});")
        val input = VariableInput(listOf("p: 1"), "", "", listOf(update))
        val engine = MvuPlugin.engine(null)
        for (amount in 1..2) {
            val result = engine.replay(input.copy(expand = { text, _ -> text.replace("{{getvar::amount}}", amount.toString()) }))
            assertEquals(JsonPrimitive(1 + amount), result.changes[1]?.get("p"))
            assertEquals(listOf(update.text), result.applied[1])
        }
    }
}
