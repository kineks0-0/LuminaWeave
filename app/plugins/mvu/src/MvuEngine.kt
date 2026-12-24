package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

internal class MvuEngine(private val cache: PluginCache?) : VariableEngine {
    private data class Seed(val books: List<String>, val ids: List<Int>, val opening: String, val user: String, val character: String, val variables: JsonObject?)
    private var seed: Seed? = null
    private var initial: JsonObject? = null
    private var initialSchema: JsonObject? = null
    private var appliedOpening = emptyList<String>()

    private suspend fun MvuSyntax.initialize(input: VariableInput) {
        val first = input.messages.firstOrNull()?.takeUnless { it.stopped || it.fromUser }
        val opening = first?.text?.takeIf { it.contains("<initvar", true) }.orEmpty()
        val key = Seed(input.initial, input.bookIds, opening, input.user, input.character, input.variables)
        if (key == seed) return
        val data = if (opening.isEmpty() && input.initial.isEmpty()) null else initial(buildJsonObject {
            put("user", input.user)
            input.variables?.let { put("variables", it) }
            put("character", input.character)
            put("initvars", JsonArray(input.initial.map(::JsonPrimitive)))
            put("initvarIds", JsonArray(input.bookIds.map(::JsonPrimitive)))
            put("opening", opening)
        })
        initial = data?.get("stat") as? JsonObject
        initialSchema = data?.get("schema") as? JsonObject
        appliedOpening = data?.get("applied")?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        seed = key
    }

    private data class Step(val revision: Int, val before: JsonObject?, val schema: JsonObject?, val blocks: List<String>, val strict: Boolean)
    private data class Result(val stat: JsonObject?, val schema: JsonObject?, val applied: List<Int>)
    private class Floor(val text: String, val blocks: List<String>) {
        var cached: Pair<Step, Result>? = null
    }
    private val previous = mutableMapOf<Int, Floor>()

    override suspend fun replay(input: VariableInput): VariableFrames = MvuSyntax.use {
        initialize(input)
        var stat = initial
        var schema = initialSchema
        val changes = mutableMapOf<Int, JsonObject>()
        val applied = mutableMapOf<Int, List<String>>()
        for (message in input.messages) {
            val before = message.trialBase ?: stat
            if (!message.fromUser && !message.stopped) {
                val floor = previous[message.id]?.takeIf { it.text == message.text }
                    ?: Floor(message.text, blocks(message.text)).also { previous[message.id] = it }
                if (floor.blocks.isNotEmpty()) {
                    val blocks = floor.blocks.map { input.expand(it, before) }
                    val step = Step(message.revision, before, schema, blocks, message.strict)
                    val result = floor.cached?.takeIf { it.first == step }?.second
                        ?: evaluate(message.id, step).also { floor.cached = step to it }
                    stat = result.stat
                    schema = result.schema
                    if (result.applied.isNotEmpty()) applied[message.id] = result.applied.map { floor.blocks[it] }
                }
            }
            stat = message.override ?: stat
            if (stat != null && stat != before) changes[message.id] = stat
        }
        if (appliedOpening.isNotEmpty()) {
            val first = input.messages.first().id
            applied[first] = applied[first].orEmpty() + appliedOpening
        }
        VariableFrames(initial, changes, applied)
    }

    private suspend fun MvuSyntax.evaluate(id: Int, step: Step): Result {
        val input = buildJsonObject {
            put("revision", step.revision)
            put("strict", step.strict)
            put("stat", step.before ?: JsonNull)
            put("schema", step.schema ?: JsonNull)
            put("blocks", JsonArray(step.blocks.map(::JsonPrimitive)))
        }.toString()
        val saved = cache?.read("frame-v5", input, id)
        val result = if (saved != null) Json.parseToJsonElement(saved).jsonObject
            else execute(input).also { cache?.write("frame-v5", input, it.toString(), id) }
        return Result(result["stat"] as? JsonObject, result["schema"] as? JsonObject,
            result.getValue("applied").jsonArray.map { it.jsonPrimitive.int })
    }
}
