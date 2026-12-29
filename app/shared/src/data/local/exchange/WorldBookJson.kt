package io.github.kineks0_0.luminaweave.data.local.exchange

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
        allowAgent = field("lumina_allow_agent") !in listOf("false", "0"),
        aiCondition = field("lumina_ai_condition").takeIf { it.isNotBlank() || "lumina_ai_condition" in this },
        originalIndex = index ?: field("originalIndex").toIntOrNull()
    )
}

internal fun EntryRules.json() = buildJsonObject {
    if (!allowAgent) put("lumina_allow_agent", false)
    aiCondition?.let { put("lumina_ai_condition", it) }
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
        directives.isNotEmpty() -> UnsupportedDirective + directives.joinToString("、")
        body.isBlank() -> "缺少正文"
        entry.invalidKey != null -> "无效的正则：${entry.invalidKey}"
        secondary.isNotEmpty() && condition == null -> "暂不支持附加条件：$logic"
        !constant && rawDepth.isNotBlank() && depth == null -> "扫描深度无效：$rawDepth"
        !constant && entry.rules.aiCondition?.isBlank() == true -> "缺少 AI 条件"
        !constant && keys.isEmpty() && entry.rules.aiCondition == null -> "缺少关键词"
        position == BookPosition.Outlet && entry.rules.outlet.isBlank() -> "缺少插槽名称"
        else -> null
    }
    return when {
        unsupported != null -> entry.copy(unsupported = unsupported, originalRule = unsupported)
        secondary.isNotEmpty() || depth != null -> entry.copy(originalRule = entry.trigger)
        else -> entry
    }
}

// 旧版强制关闭了不支持的条目。仅对仍被锁定且可定位原文的条目恢复开关。
internal fun WorldBook.restoreLockedEntries(saved: List<WorldEntry>): List<WorldEntry> {
    val originals by lazy { entries.associateBy { it.rules.originalIndex } }
    return saved.map { entry ->
        val error = entry.unsupported ?: return@map entry
        val index = entry.rules.originalIndex ?: return@map entry
        val original = originals[index] ?: return@map entry
        if (original.unsupported != null) return@map entry.copy(enabled = original.enabled)
        if (!error.startsWith("无效的正则：") || "{{" !in error) return@map entry
        if (entry.keys != original.keys || entry.secondaryKeys != original.secondaryKeys) entry
        else entry.copy(enabled = original.enabled, unsupported = null, originalRule = original.originalRule)
    }
}

private val BookPosition.code get() = when (this) {
    BookPosition.BeforeCharacter -> 0
    BookPosition.AfterCharacter -> 1
    BookPosition.AtDepth -> 4
    BookPosition.Outlet -> 7
    BookPosition.Default -> -1
}

// 保留未识别的规则。导入优先读取 extensions，修改时同步原卡使用的字段和别名。
private fun WorldEntry.exportLocked(old: JsonObject): JsonObject {
    val original = old.toWorldEntry(requireNotNull(rules.originalIndex))
    val fields = old.toMutableMap()
    val extra = (old["extensions"] as? JsonObject)?.toMutableMap()
    fun update(key: String, value: JsonElement, alias: String? = null) {
        fields[key] = value
        if (extra?.containsKey(key) == true) extra[key] = value
        if (alias != null) {
            if (alias in fields) fields[alias] = value
            if (extra?.containsKey(alias) == true) extra[alias] = value
        }
    }
    if (title != original.title) update("comment", JsonPrimitive(title), "name")
    if (text != original.text) {
        val directives = old.field("content").splitDirectives().first
        update("content", JsonPrimitive((directives + text).joinToString("\n")))
    }
    if (position != original.position) update("position", JsonPrimitive(position.code))
    if (insertionOrder != original.insertionOrder) update("order", JsonPrimitive(insertionOrder), "insertion_order")
    if (rules.depth != original.rules.depth) update("depth", JsonPrimitive(rules.depth))
    if (rules.role != original.rules.role) update("role", JsonPrimitive(roles.indexOf(rules.role)))
    if (rules.outlet != original.rules.outlet) update("outletName", JsonPrimitive(rules.outlet), "outlet_name")
    if (extra != null) fields["extensions"] = JsonObject(extra)
    return JsonObject(fields)
}

internal fun WorldBook.exportJson() = exportBook().toString()

internal fun WorldBook.exportBook(): JsonObject {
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
                        entry.exportLocked(old).forEach { (key, value) -> put(key, value) }
                        put("enabled", entry.enabled)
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
                        put("position", entry.position.code)
                        put("order", entry.insertionOrder)
                    }
                    put("uid", i)
                    put("comment", entry.title)
                    put("disable", !entry.enabled)
                }
            }
        }
    }
}
