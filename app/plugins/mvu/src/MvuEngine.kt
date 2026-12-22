package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.*

private val init = Regex("""<initvar\b[^>]*>([\s\S]*?)</initvar>""", RegexOption.IGNORE_CASE)
private val update = Regex("""<UpdateVariable\b[^>]*>([\s\S]*?)</UpdateVariable>""", RegexOption.IGNORE_CASE)
private val patch = Regex("""<json_?patch\b[^>]*>([\s\S]*?)</json_?patch>""", RegexOption.IGNORE_CASE)
private val comments = Regex("""<Analysis\b[^>]*>[\s\S]*?</Analysis>|<!--[\s\S]*?-->""", RegexOption.IGNORE_CASE)
private val names = Regex("""\{\{(user|char)\}\}|<(user|char)>""", RegexOption.IGNORE_CASE)
private val fence = Regex("""^```(?:yaml|json)?\s*|\s*```$""", RegexOption.IGNORE_CASE)
private val call = Regex("""_\.(set|add|assign|insert|remove|delete|unset|push)\s*\(""")
private val separator = Regex("""[\s;]+|//[^\r\n]*|/\*[\s\S]*?\*/""")
private fun String.unfenced() = trimIndent().trim().replace(fence, "")

// 只读取数据节点，角色卡中的日期、时间和 yes/no 都是字符串。
private fun Node.json(): JsonElement = when (this) {
    is MappingNode -> JsonObject(value.associate { (it.keyNode as ScalarNode).value to it.valueNode.json() })
    is SequenceNode -> JsonArray(value.map { it.json() })
    is ScalarNode -> if (!isPlain) JsonPrimitive(value) else when (value.lowercase()) {
        "", "~", "null" -> JsonNull
        "true", "false" -> JsonPrimitive(value.equals("true", true))
        else -> value.toLongOrNull()?.let(::JsonPrimitive)
            ?: value.toDoubleOrNull()?.takeIf { it.isFinite() }?.let(::JsonPrimitive) ?: JsonPrimitive(value)
    }
    else -> error("无效的变量值")
}

internal class MvuEngine(private val cache: PluginCache?) : VariableEngine {
    private val yaml by lazy { Yaml(SafeConstructor(LoaderOptions().apply { maxAliasesForCollections = 0 })) }
    private fun parse(text: String) = yaml.compose(text.reader()).json()

    private data class Seed(val books: List<String>, val opening: List<String>, val user: String, val character: String)
    private var seed: Seed? = null
    private var initial: JsonObject? = null
    private val appliedOpening = mutableListOf<String>()

    private fun initialize(input: VariableInput): JsonObject? {
        val first = input.messages.firstOrNull()?.takeUnless { it.stopped || it.fromUser }
        val opening = first?.let { init.findAll(it.text).map { block -> block.value }.toList() }.orEmpty()
        val key = Seed(input.initial, opening, input.user, input.character)
        if (key == seed) return initial
        appliedOpening.clear()
        fun read(texts: List<String>): JsonObject? {
            var result: JsonObject? = null
            for (source in texts) {
                val value = runCatching {
                    val raw = init.find(source)?.groupValues?.get(1) ?: source
                    val text = names.replace(parse(raw.unfenced()).jsonObject.toString()) { match ->
                        val name = if (match.value.contains("user", true)) input.user else input.character
                        JsonPrimitive(name).toString().removeSurrounding("\"")
                    }
                    Json.parseToJsonElement(text).jsonObject
                }.getOrNull() ?: continue
                if (texts === opening) appliedOpening.add(source)
                result = result.merge(value).jsonObject
            }
            return result
        }
        seed = key
        initial = read(opening) ?: read(input.initial)
        return initial
    }

    private data class Step(val revision: Int, val before: JsonObject?, val blocks: List<String>)
    private data class Result(val stat: JsonObject?, val applied: List<Int>)
    private class Floor(val text: String) {
        val blocks = if ("<" !in text) emptyList() else update.findAll(text).map { it.value to it.groupValues[1] }.toList()
        var cached: Pair<Step, Result>? = null
    }
    private val previous = mutableMapOf<Int, Floor>()

    override suspend fun replay(input: VariableInput): VariableFrames {
        var stat = initialize(input)
        val changes = mutableMapOf<Int, JsonObject>()
        val applied = mutableMapOf<Int, List<String>>()
        for (message in input.messages) {
            val before = stat
            if (!message.fromUser && !message.stopped) {
                val floor = previous[message.id]?.takeIf { it.text == message.text }
                    ?: Floor(message.text).also { previous[message.id] = it }
                if (floor.blocks.isNotEmpty()) {
                    val blocks = floor.blocks.map { input.expand(it.second, before) }
                    val step = Step(message.revision, before, blocks)
                    val result = floor.cached?.takeIf { it.first == step }?.second
                        ?: evaluate(message.id, step).also { floor.cached = step to it }
                    stat = result.stat
                    if (result.applied.isNotEmpty()) applied[message.id] = result.applied.map { floor.blocks[it].first }
                }
            }
            stat = message.override ?: stat
            if (stat != null && stat != before) changes[message.id] = stat
        }
        if (appliedOpening.isNotEmpty()) {
            val first = input.messages.first().id
            applied[first] = appliedOpening + applied[first].orEmpty()
        }
        return VariableFrames(initial, changes, applied)
    }

    private suspend fun evaluate(id: Int, step: Step): Result {
        val key = cache?.let {
            buildJsonArray {
                add(step.revision)
                add(step.before ?: JsonNull)
                step.blocks.forEach { add(it) }
            }.toString()
        }
        if (key != null) {
            cache.read("frame-v2", key, id)?.let {
                val saved = Json.parseToJsonElement(it).jsonObject
                return Result(saved["stat"] as? JsonObject, saved.getValue("applied").jsonArray.map { i -> i.jsonPrimitive.int })
            }
        }
        var stat = step.before
        val applied = mutableListOf<Int>()
        for ((index, block) in step.blocks.withIndex()) {
            // 每个更新块独立提交，未闭合或有一条指令失败时整块保留在正文中。
            stat = runCatching { applyBlock(stat ?: JsonObject(emptyMap()), block) }.getOrNull() ?: continue
            applied.add(index)
        }
        if (key != null) {
            val value = buildJsonObject {
                put("stat", stat ?: JsonNull)
                put("applied", JsonArray(applied.map(::JsonPrimitive)))
            }
            cache.write("frame-v2", key, value.toString(), id)
        }
        return Result(stat, applied)
    }

    private fun applyBlock(start: JsonObject, source: String): JsonObject {
        val body = source.replace(comments, "").replace(init, "")
        val tags = patch.findAll(body).toList()
        val text = body.replace(patch, "").unfenced()
        val array = tags.isEmpty() && text.startsWith("[")
        val operations = if (array) Json.parseToJsonElement(text).jsonArray
            else tags.map { it.groupValues[1].unfenced() }.filter { it.isNotBlank() }
                .flatMap { Json.parseToJsonElement(it).jsonArray }
        var stat: JsonElement = start
        var cursor = 0
        var executed = false
        while (!array && cursor < text.length) {
            val gap = separator.matchAt(text, cursor)
            if (gap != null) {
                cursor = gap.range.last + 1
                continue
            }
            val match = requireNotNull(call.matchAt(text, cursor))
            var quote: Char? = null
            val begin = match.range.last + 1
            var end = begin
            while (end < text.length) {
                val c = text[end]
                when {
                    quote != null -> if (c == '\\') end++ else if (c == quote) quote = null
                    c == '\'' || c == '"' -> quote = c
                    c == ')' -> break
                }
                end++
            }
            require(end < text.length)
            stat = stat.legacy(match.groupValues[1], parse("[" + text.substring(begin, end) + "]").jsonArray)
            executed = true
            cursor = end + 1
        }
        require(executed || operations.isNotEmpty())
        for (op in operations) stat = stat.patch(op.jsonObject)
        return stat.jsonObject
    }
}
