package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal fun JsonObject.entryRows() = when (val rows = get("entries")) {
    is JsonArray -> rows.toList()
    is JsonObject -> rows.values.toList()
    else -> null
}

internal fun importBook(json: String): WorldBook {
    val root = Json.parseToJsonElement(json.removePrefix("\uFEFF")).jsonObject
    val rows = requireNotNull(root.entryRows())
    require(rows.all { it is JsonObject && "content" in it })
    return readWorldBook(Uuid.random().toString(), root.field("name").trim().ifBlank { "导入的世界书" }, root.toString())
}

private fun JsonObject.field(vararg names: String): String {
    val extra = this["extensions"] as? JsonObject
    return names.firstNotNullOfOrNull { name ->
        ((extra?.get(name) ?: get(name)) as? JsonPrimitive)?.contentOrNull
    }.orEmpty()
}

private fun JsonObject.words(name: String, alias: String) = ((get(name) ?: get(alias)) as? JsonArray).orEmpty()
    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }

private val logicOrder = listOf(KeyCondition.AnyOf, KeyCondition.NotAll, KeyCondition.NoneOf, KeyCondition.AllOf)
private val roles = listOf(PromptRole.System, PromptRole.User, PromptRole.Assistant)

internal fun JsonObject.entryRules(index: Int? = null): EntryRules {
    fun int(vararg names: String, default: Int = 0) = field(*names).toIntOrNull()?.coerceAtLeast(0) ?: default
    fun flag(vararg names: String) = field(*names) in listOf("true", "1")
    return EntryRules(
        regex = field("use_regex", "useRegex").toBooleanStrictOrNull(),
        whole = flag("matchWholeWords", "match_whole_words"),
        depth = int("depth", default = 4), role = roles.getOrElse(int("role")) { PromptRole.System },
        probability = if (field("useProbability", "use_probability") == "false") 100.0
            else field("probability").toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 100.0,
        delay = int("delay"), sticky = int("sticky"), cooldown = int("cooldown"),
        recursionOnly = flag("delayUntilRecursion", "delay_until_recursion") || int("delayUntilRecursion", "delay_until_recursion") > 0,
        excludeRecursion = flag("excludeRecursion", "exclude_recursion"),
        preventRecursion = flag("preventRecursion", "prevent_recursion"),
        group = field("group"), weight = int("groupWeight", "group_weight", default = 100),
        priority = flag("groupOverride", "group_override"), outlet = field("outletName", "outlet_name"),
        originalIndex = index ?: field("originalIndex").toIntOrNull()
    )
}

internal fun EntryRules.json() = buildJsonObject {
    regex?.let { put("use_regex", it) }
    put("matchWholeWords", whole)
    put("depth", depth)
    put("role", roles.indexOf(role))
    put("probability", probability)
    put("useProbability", probability < 100)
    put("delay", delay)
    put("sticky", sticky)
    put("cooldown", cooldown)
    put("delayUntilRecursion", recursionOnly)
    put("excludeRecursion", excludeRecursion)
    put("preventRecursion", preventRecursion)
    put("group", group)
    put("groupWeight", weight)
    put("groupOverride", priority)
    put("outletName", outlet)
    originalIndex?.let { put("originalIndex", it) }
}

internal fun JsonObject.toWorldEntry(index: Int): WorldEntry {
    val keys = words("keys", "key")
    val constant = field("constant") == "true"
    val secondary = if (!constant && field("selective") == "true") words("secondary_keys", "keysecondary") else emptyList()
    val logic = field("selectiveLogic", "selective_logic").ifBlank { "0" }
    val condition = logic.toIntOrNull()?.let(logicOrder::getOrNull)
    val rawDepth = field("scan_depth", "scanDepth")
    val depth = rawDepth.toIntOrNull()?.takeIf { it >= 0 }
    val position = when (field("position")) {
        "0", "before_char" -> BookPosition.BeforeCharacter
        "1", "after_char" -> BookPosition.AfterCharacter
        "4", "at_depth" -> BookPosition.AtDepth
        "7", "outlet" -> BookPosition.Outlet
        else -> BookPosition.Default
    }
    val (directives, body) = field("content").splitDirectives()
    val entry = WorldEntry(
        title = field("name").ifBlank { field("comment") }.ifBlank { "条目 ${index + 1}" },
        text = body, keys = keys, constant = constant,
        enabled = field("enabled") != "false" && field("disable") != "true",
        caseSensitive = field("case_sensitive", "caseSensitive") == "true",
        secondaryKeys = secondary, condition = condition ?: KeyCondition.AnyOf, scanDepth = depth,
        position = position, insertionOrder = field("insertion_order", "order").toDoubleOrNull()?.takeIf { it.isFinite() },
        rules = entryRules(index)
    )
    val unsupported = when {
        directives.isNotEmpty() -> "暂不支持条目指令：${directives.joinToString("、")}"
        body.isBlank() -> "缺少正文"
        entry.invalidKey != null -> "无效的正则：${entry.invalidKey}"
        secondary.isNotEmpty() && condition == null -> "暂不支持附加条件：$logic"
        !constant && rawDepth.isNotBlank() && depth == null -> "扫描深度无效：$rawDepth"
        !constant && keys.isEmpty() -> "缺少关键词"
        position == BookPosition.Outlet && entry.rules.outlet.isBlank() -> "缺少插槽名称"
        else -> null
    }
    return when {
        unsupported != null -> entry.copy(enabled = false, unsupported = unsupported, originalRule = unsupported)
        secondary.isNotEmpty() || depth != null -> entry.copy(originalRule = entry.trigger)
        else -> entry
    }
}

// 旧版把含宏的正则连同停用状态写入编辑版。只解除仍由导入错误锁定的条目。
internal fun WorldBook.restoreMacroKeys(saved: List<WorldEntry>): List<WorldEntry> {
    val originals by lazy { entries.associateBy { it.rules.originalIndex } }
    return saved.map { entry ->
        val error = entry.unsupported ?: return@map entry
        if (!error.startsWith("无效的正则：") || "{{" !in error) return@map entry
        val original = originals[entry.rules.originalIndex] ?: return@map entry
        if (original.unsupported != null || entry.keys != original.keys || entry.secondaryKeys != original.secondaryKeys) entry
        else entry.copy(enabled = original.enabled, unsupported = null, originalRule = original.originalRule)
    }
}

internal fun WorldBook.exportJson(): String {
    val original = originalJson.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it).jsonObject }
    val rows = original?.entryRows()
    return buildJsonObject {
        original?.forEach { (key, value) -> put(key, value) }
        put("name", title)
        putJsonObject("entries") {
            entries.forEachIndexed { i, entry ->
                val old = entry.rules.originalIndex?.let { rows?.getOrNull(it) } as? JsonObject
                putJsonObject(i.toString()) {
                    if (entry.unsupported != null && old != null) {
                        old.forEach { (key, value) -> put(key, value) }
                        put("enabled", false)
                    } else {
                        entry.rules.copy(originalIndex = null).json().forEach { (key, value) -> put(key, value) }
                        put("content", entry.text)
                        put("key", JsonArray(entry.keys.map(::JsonPrimitive)))
                        put("keysecondary", JsonArray(entry.secondaryKeys.map(::JsonPrimitive)))
                        put("constant", entry.constant)
                        put("selective", entry.secondaryKeys.isNotEmpty())
                        put("selectiveLogic", logicOrder.indexOf(entry.condition))
                        put("caseSensitive", entry.caseSensitive)
                        put("scanDepth", entry.scanDepth)
                        put("position", when (entry.position) {
                            BookPosition.BeforeCharacter -> 0
                            BookPosition.AfterCharacter -> 1
                            BookPosition.AtDepth -> 4
                            BookPosition.Outlet -> 7
                            BookPosition.Default -> -1
                        })
                        put("order", entry.insertionOrder)
                    }
                    put("uid", i)
                    put("comment", entry.title)
                    put("disable", !entry.enabled)
                }
            }
        }
    }.toString()
}
