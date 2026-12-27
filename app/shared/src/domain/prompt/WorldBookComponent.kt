package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.regex.Target
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.regex.applyScripts
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import kotlin.random.Random
import kotlinx.serialization.json.*

internal const val BookEvents = "host:worldBook"

internal class BookQuestions {
    val asked = mutableSetOf<String>()
    val batches = mutableMapOf<List<String>, MutableMap<String, String>>()
}

internal data class ScanOptions(
    val path: List<ChatMessage> = emptyList(), val chat: Int = 0,
    val recursion: Int = 0, val budget: Int = 0, val model: ChatModel? = null, val afterRegex: Boolean = false,
    val plotOnly: Boolean = false,
    val aiHits: Set<String> = emptySet(),
    val questions: BookQuestions? = null,
    val agentQueries: Set<String> = emptySet(), val agentResults: Map<String, MutableList<String>> = emptyMap(),
    val agentBudget: Int? = null, val hidden: Boolean = false
) {
    // 只记录真正收到回复的轮次。分叉沿用共同前缀，预览和重新生成不推进计数。
    val turns by lazy { path.count { !it.fromUser && it.parentId != 0 } }
    val lastHits by lazy {
        buildMap {
            var age = 0
            for (message in path.asReversed()) {
                if (message.fromUser || message.parentId == 0) continue
                age++
                val payload = message.extension(BookEvents) ?: continue
                for (key in Json.parseToJsonElement(payload).jsonArray) putIfAbsent(key.jsonPrimitive.content, age)
            }
        }
    }
}

internal data class BookInjection(val depth: Int? = null, val outlet: String? = null, val activation: String? = null)
private val WorldEntry.groupPosition get() = when (position) {
    BookPosition.AtDepth, BookPosition.Outlet -> BookPosition.Default
    else -> position
}

private data class ScanMessage(val location: String, val text: String, val prompt: String)
private class Candidate(val entry: WorldEntry, val label: String, val key: String, input: PromptInput, scan: ScanOptions) {
    private val matcher by lazy { entry.matcher(input::expand) }
    var reason = ""
    var evidence = ""
    var sticky = false
    val queries by lazy {
        if (scan.agentQueries.isEmpty() || sticky || entry.constant || !entry.rules.allowAgent ||
            (entry.scanDepth ?: input.scanDepth) == 0) emptyList()
        else scan.agentQueries.filter { term ->
            entry.keys.any { matcher.containsKey(term, it) } ||
                entry.title.contains(term, ignoreCase = true) || entry.text.contains(term, ignoreCase = true)
        }
    }
    val assisted get() = queries.isNotEmpty()
    var supplemental = false
    var part: PromptPart? = null

    fun matches(recent: List<ScanMessage>, debug: Boolean, scan: ScanOptions): Boolean {
        if (sticky || entry.constant) {
            reason = if (sticky) "持续生效" else "常驻"
            return true
        }
        if (!keywords(recent, debug)) return false
        val condition = entry.rules.aiCondition ?: return true
        if (recent.isEmpty() || condition.isBlank()) return false
        val questions = scan.questions
        if (questions != null && questions.asked.add(key)) {
            val context = recent.filter { it.prompt.isNotBlank() }.map { "${it.location}：${it.prompt}" }
            questions.batches.getOrPut(context) { mutableMapOf() }[key] = condition
        }
        val hit = key in scan.aiHits
        reason = if (hit) "AI 条件成立" else "AI 条件未确认"
        return hit
    }

    private fun keywords(recent: List<ScanMessage>, debug: Boolean): Boolean {
        val primary = recent.firstNotNullOfOrNull { message ->
            entry.keys.firstOrNull { matcher.containsKey(message.text, it) }?.let { it to message }
        }
        supplemental = primary == null && entry.keys.isNotEmpty()
        if (supplemental && !assisted) {
            reason = if (recent.isEmpty()) "扫描范围为空" else "主关键词未命中 · 最近 ${recent.size} 条消息"
            evidence = entry.trigger
            return false
        }
        if (primary != null) {
            val (key, message) = primary
            reason = "${message.location} 命中「$key」"
            evidence = message.text
        } else if (assisted) reason = "聊天辅助补查「${queries.first()}」"
        else if (entry.rules.aiCondition == null) return false
        if (entry.secondaryKeys.isEmpty()) return true
        val matches = entry.secondaryKeys.mapNotNull { word ->
            recent.firstOrNull { matcher.containsKey(it.text, word) }?.let { word to it }
        }
        if (debug) {
            val found = matches.joinToString("、") { it.first }
            reason += " · 附加词${entry.condition.label}，" + if (found.isEmpty()) "均未命中" else "命中「$found」"
            evidence = (listOfNotNull(primary?.second) + matches.map { it.second }).distinct().joinToString("\n") {
                "${it.location} · ${it.text}"
            }
        }
        if (entry.condition.accepts(matches.size, entry.secondaryKeys.size)) return true
        reason = "附加条件未满足 · $reason"
        return false
    }
}

private fun List<Candidate>.winner(random: Random): Candidate {
    firstOrNull { it.sticky }?.let { return it }
    firstOrNull { it.entry.rules.priority }?.let { return it }
    val total = sumOf { it.entry.rules.weight.toLong() }
    if (total == 0L) return first()
    var draw = random.nextLong(total)
    return first { draw -= it.entry.rules.weight; draw < 0 }
}

/** 插件传入的局部书目不继承用户的扫描配置。 */
internal fun worldBookComponent(
    books: List<WorldBook>? = null, scanDepth: Int? = null, source: String = "世界书",
    localScripts: List<RegexScript> = emptyList()
) = PromptComponent { input ->
    if (books == null && !input.settings.worldBooks) {
        skip(source, "预设已关闭")
        return@PromptComponent
    }
    val scripts = if (books == null) input.scripts else localScripts
    val scan = if (books == null) input.scan else ScanOptions()
    val defaultDepth = scanDepth ?: if (books == null) input.scanDepth else DefaultScanDepth
    val disabledGroups = if (books != null) emptySet() else input.settings.blocks.filter { it.bookGroup && !it.enabled }
        .mapTo(mutableSetOf()) { (it.step() as BookGroup).position }
    val all = mutableListOf<Candidate>()
    for (book in books ?: input.books) for ((index, entry) in book.orderedEntries.withIndex()) {
        val scope = if (books == null) input.bookSources[book.id] else null
        val location = if (entry.position == BookPosition.Default) "" else " · ${entry.position.label}"
        val label = (scope?.let { "$source（$it）" } ?: source) + "$location · ${book.title} · ${entry.title}"
        if (input.story != null && entry.title.contains("[initvar]", ignoreCase = true)) {
            skip(label, "已用作变量初始值")
            continue
        }
        if (scan.plotOnly && entry.title.contains("[mvu_update]", true) && !entry.title.contains("[mvu_plot]", true)) {
            skip(label, "仅用于 MVU 解析")
            continue
        }
        if (entry.groupPosition in disabledGroups) {
            skip(label, "预设已关闭此分组")
            continue
        }
        if (!entry.enabled || entry.unsupported != null || entry.invalidKey != null) {
            skip(label, entry.unsupported ?: entry.invalidKey?.let { "正则无效：$it" } ?: "条目已停用")
            continue
        }
        val rules = entry.rules
        val item = Candidate(entry, label, "${book.id}:${rules.originalIndex ?: index}:${entry.title}", input, scan)
        if (rules.delay > 0 && scan.turns < rules.delay) {
            skip(label, "延迟触发")
            continue
        }
        if (rules.sticky > 0 || rules.cooldown > 0) {
            val age = scan.lastHits[item.key]
            if (age != null && age <= rules.sticky) item.sticky = true
            else if (age != null && age - rules.sticky <= rules.cooldown) {
                skip(label, "冷却中")
                continue
            }
        }
        all.add(item)
    }
    // 深度包含本轮输入。原文匹配无需执行提示词正则，AI 条件始终只读取过滤后的正文。
    val window = all.maxOfOrNull {
        if (it.sticky || it.entry.constant) 0 else it.entry.scanDepth ?: defaultDepth
    } ?: 0
    val messages = buildList {
        val filtered = scan.afterRegex || scan.questions != null
        if (window > 0 && input.turn.isNotBlank()) {
            val prompt = if (filtered) input.promptTurn else ""
            add(ScanMessage("本轮输入", if (scan.afterRegex) prompt else input.turn, prompt))
        }
        for (index in input.history.indices.reversed()) {
            if (size >= window) break
            val message = input.history[index]
            val prompt = if (filtered) input.promptHistory[index] else ""
            add(ScanMessage("消息 ${message.id}", if (scan.afterRegex) prompt else message.text, prompt))
        }
    }
    val pending = all.toMutableList()
    val extra = mutableListOf<ScanMessage>()
    val groups = mutableSetOf<String>()
    val random = Random((scan.chat.toLong() shl 32) + (input.sent?.parentId ?: scan.path.lastOrNull()?.id ?: 0))
    var remaining = scan.budget
    var agentRemaining = scan.agentBudget ?: Int.MAX_VALUE
    for (step in 0..scan.recursion) {
        val hits = pending.filter { item ->
            val entry = item.entry
            val rules = entry.rules
            val depth = entry.scanDepth ?: defaultDepth
            val recent = messages.subList(0, minOf(depth, messages.size))
            when {
                !item.sticky && rules.recursionOnly && step == 0 -> { item.reason = "仅递归触发"; false }
                rules.excludeRecursion && step > 0 -> false
                else -> item.matches(if (extra.isEmpty()) recent else recent + extra, debug, scan)
            }
        }
        // 等本层判断完成后再参与互斥组、预算和下一层扫描。
        if (scan.questions?.batches?.isNotEmpty() == true || hits.isEmpty()) break
        pending.removeAll(hits.toSet())
        val eligible = hits.filter {
            val chance = it.entry.rules.probability
            val pass = it.sticky || chance >= 100 || random.nextDouble(100.0) < chance
            if (!pass) it.reason = "概率未命中"
            pass
        }
        val winners = eligible.filter { it.entry.rules.group.isNotBlank() }.groupBy { it.entry.rules.group }
            .mapValues { it.value.winner(random) }
        val before = extra.size
        for (item in eligible) {
            val entry = item.entry
            val rules = entry.rules
            if (rules.group.isNotBlank() && (rules.group in groups || winners[rules.group] !== item)) {
                item.reason = "互斥组未选中 · ${rules.group}"
                continue
            }
            val depth = rules.depth.takeIf { entry.position == BookPosition.AtDepth }
            val outlet = rules.outlet.takeIf { entry.position == BookPosition.Outlet }
            val start = item.key.takeIf { !item.sticky && (rules.sticky > 0 || rules.cooldown > 0) }
            val raw = input.expand(entry.text)
            val body = scripts.applyScripts(raw, Target.Book, depth, expand = input::expand)
            if (body.isBlank()) {
                item.reason = "正则移除"
                continue
            }
            if (body != raw && debug) {
                item.reason += " · 正则替换"
                item.evidence += "\n替换前：$raw"
            }
            val sourceLabel = if (item.assisted) "${item.label} · 聊天辅助" else item.label
            val part = PromptPart(if (depth == null) "system" else rules.role.wire, body, sourceLabel,
                purpose = PromptPurpose.WorldBook, injection = if (depth != null || outlet != null || start != null)
                    BookInjection(depth, outlet, start) else null)
            if (scan.budget > 0 || item.supplemental && scan.agentBudget != null) {
                val cost = countInput(scan.model, listOf(part)).total - 3
                if (item.supplemental && cost > agentRemaining) {
                    item.reason = "超出聊天辅助预算"
                    continue
                }
                if (scan.budget > 0 && cost > remaining) {
                    item.reason = "超出世界书预算"
                    continue
                }
                if (item.supplemental) agentRemaining -= cost
                remaining -= cost
            }
            item.part = part
            for (query in item.queries) scan.agentResults[query]?.add(body)
            groups.add(rules.group)
            if (step < scan.recursion && !rules.preventRecursion) extra.add(ScanMessage(entry.title, raw, body))
        }
        if (extra.size == before) break
    }
    for (item in all) {
        val part = item.part
        if (part == null) skip(item.label, item.reason, item.evidence)
        else add(part, item.reason, item.evidence, item.entry.groupPosition)
    }
}
