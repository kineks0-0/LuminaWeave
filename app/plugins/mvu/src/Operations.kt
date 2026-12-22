package io.github.kineks0_0.luminaweave.plugins

import kotlinx.serialization.json.*

internal fun JsonElement?.merge(value: JsonElement): JsonElement = when {
    this is JsonObject && value is JsonObject -> JsonObject(this + value.mapValues { (key, item) -> this[key].merge(item) })
    this is JsonArray && value is JsonArray -> JsonArray(List(maxOf(size, value.size)) { i ->
        value.getOrNull(i)?.let { getOrNull(i).merge(it) } ?: get(i)
    })
    else -> value
}

private fun JsonElement.at(path: List<String>) = path.fold(this) { node, key ->
    if (node is JsonArray) node[key.toInt()] else node.jsonObject.getValue(key)
}

private fun JsonElement.edit(path: List<String>, op: String, value: JsonElement? = null, depth: Int = 0): JsonElement {
    if (depth == path.size) return requireNotNull(value)
    val key = path[depth]
    val last = depth == path.lastIndex
    if (this is JsonArray) {
        val items = toMutableList()
        val i = if (last && key == "-" && op == "add") size else key.toInt()
        when {
            !last -> items[i] = items[i].edit(path, op, value, depth + 1)
            op == "remove" -> items.removeAt(i)
            op == "add" -> items.add(i, requireNotNull(value))
            else -> items[i] = requireNotNull(value)
        }
        return JsonArray(items)
    }
    val items = jsonObject
    if (!last) return JsonObject(items + (key to items.getValue(key).edit(path, op, value, depth + 1)))
    require(op == "add" || key in items)
    return JsonObject(if (op == "remove") items - key else items + (key to requireNotNull(value)))
}

private fun Double.number(): JsonPrimitive {
    require(isFinite())
    return if (toLong().toDouble() == this) JsonPrimitive(toLong()) else JsonPrimitive(this)
}

private fun JsonElement.changed(value: JsonElement, delta: Boolean, legacy: Boolean = false): JsonElement {
    val pair = (this as? JsonArray)?.takeIf { it.size == 2 && it[0] !is JsonArray &&
        (it[1] as? JsonPrimitive)?.isString == true }
    val before = pair?.first() ?: this
    val number = (before as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
    val amount = (value as? JsonPrimitive)?.doubleOrNull
    val next = when {
        delta -> (requireNotNull(number) + requireNotNull(amount)).number()
        (pair != null || legacy) && number != null && amount != null -> amount.number()
        else -> value
    }
    return if (pair != null && next !is JsonArray) JsonArray(listOf(next, pair[1])) else next
}

private fun JsonElement.pointer(): List<String> {
    val text = jsonPrimitive.content
    if (text.isEmpty()) return emptyList()
    require(text.startsWith('/'))
    return text.drop(1).split('/').map { it.replace("~1", "/").replace("~0", "~") }
}

internal fun JsonElement.patch(op: JsonObject): JsonElement {
    val type = op.getValue("op").jsonPrimitive.content
    val path = (if (type == "move") op["to"] ?: op.getValue("path") else op.getValue("path")).pointer()
    return when (type) {
        "test" -> also { require(at(path) == op.getValue("value")) }
        "delta", "replace" -> edit(path, "replace", at(path).changed(op.getValue("value"), type == "delta"))
        "remove" -> edit(path, "remove")
        "add", "insert" -> edit(path, "add", op.getValue("value"))
        "move", "copy" -> {
            val from = op.getValue("from").pointer()
            val source = at(from)
            (if (type == "move") edit(from, "remove") else this).edit(path, "add", source)
        }
        else -> error("未知补丁")
    }
}

private val part = Regex("""\["((?:\\.|[^"\\])*)"\]|\['((?:\\.|[^'\\])*)'\]|[^.\[\]]+""")

internal fun JsonElement.legacy(command: String, args: JsonArray): JsonElement {
    val path = part.findAll(args.first().jsonPrimitive.content.trim(' ', '"', '\'', '`')).map {
        it.groups[1]?.value ?: it.groups[2]?.value ?: it.value
    }.toList()
    val value = args.last()
    val current = runCatching { at(path) }.getOrNull()
    return when (command) {
        "set", "add" -> {
            require(args.size >= 2)
            if (current == null && command == "set") return this
            edit(path, "replace", requireNotNull(current).changed(value, command == "add", legacy = true))
        }
        "delete", "unset", "remove" -> {
            val target = if (args.size == 1) path else path + args[1].jsonPrimitive.content
            if (runCatching { at(target) }.isFailure) return this
            edit(target, "remove")
        }
        else -> when {
            args.size == 3 -> edit(path + args[1].jsonPrimitive.content, "add", value)
            current is JsonArray -> edit(path + "-", "add", value)
            current is JsonObject && value is JsonObject -> edit(path, "replace", current.merge(value))
            else -> error("无法插入变量")
        }
    }
}
