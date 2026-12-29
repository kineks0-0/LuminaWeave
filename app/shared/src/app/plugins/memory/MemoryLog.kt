package io.github.kineks0_0.luminaweave.app.plugins.memory

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.database.StorageWriter
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.ChatFailure
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.sdk.*
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val MemorySource.firstIncluded get() = range.firstOrNull { filtered[it]?.isBlank() != true }

internal fun String.memoryPath() = trim().trim('/').takeIf { it.isNotBlank() }
internal val Fact.uniquePath get() = if (table == null) path.memoryPath() else null
internal val Fact.directory get() = if (table == null) uniquePath.orEmpty() else path.trim('/')

// 旧日志的同一路径可能有多个 ID，后续操作仍可引用旧 ID，只展示最后写入的记录。
private fun Fact.isCurrent(paths: Map<String, Fact>): Boolean {
    val key = uniquePath ?: return true
    return paths[key]?.id == id
}

private fun Fact.read(mapped: Boolean, schemas: Map<String, MemorySchema>): Fact {
    if (!mapped || table != "item") return this
    val visible = fields - inventoryFields
    return copy(fields = visible, content = schemas.getValue("item").describe(visible))
}

internal data class MemoryEntry(
    val fact: Fact, val recordedAt: Int, val source: MemorySource?, val manual: Boolean,
    val dependencies: List<MemorySource> = emptyList(), val itemOwners: Set<String> = emptySet()
) {
    val directory = fact.directory
    val recordedLabel get() = "记录于第 $recordedAt 条"
    val origin get() = source?.let { "来源 · ${it.label}" } ?: recordedLabel
    val evidence = source ?: if (manual) MemorySource(recordedAt - 1 until recordedAt, manual = true)
        else MemorySource(0 until recordedAt)
    // 修正事件时保留最初的剧情位置和后续补充依据，手动写入本身没有原文。
    val eventSources = if (fact.table == "event") {
        (dependencies + listOfNotNull(source)).filter { it.firstIncluded != null }
            .distinctBy { it.range }.sortedBy { it.firstIncluded }
    } else emptyList()
}

internal data class MemoryPosition(
    val path: List<ChatMessage>, val references: Int, val entries: List<MemoryEntry>, val summaries: List<MemorySummary>,
    val schemas: Map<String, MemorySchema>, val version: Int, val sequence: Int, val mapped: Boolean
) {
    fun eventsAt(place: String) = entries.filter { it.fact.table == "event" && it.fact.fields["place"] == place }
        .sortedBy { it.eventSources.firstOrNull()?.firstIncluded ?: it.recordedAt - 1 }

    fun directory(path: String): List<MemoryEntry> {
        val name = path.trim('/')
        val prefix = "$name/"
        return entries.filter { it.directory == name || it.directory.startsWith(prefix) }
    }

    fun table(id: String, where: Map<String, String> = emptyMap()): MemoryTable? {
        val schema = schemas[id] ?: return null
        val rows = entries.filter { row ->
            row.fact.table == id && where.all { (key, value) -> row.fact.fields[key] == value }
        }.map { row ->
            MemoryRecord(row.fact, row.recordedAt, row.source?.range?.let { it.first + 1..it.last + 1 })
        }
        return MemoryTable(id, schema.label, schema.columns, rows)
    }
}

internal fun progressPrefix(version: Int) = if (version == 0) "" else "memory:$version:"

internal class MemoryDraft(val log: MemoryLog) {
    val progress = mutableListOf<NativeRow>()
}

private val memoryId = Regex("M[0-9]+")

private fun List<Change>.placesFirst(current: Map<String, Fact>, prior: List<Fact>): List<Change> {
    fun Change.target() = if (id == null) table else current[id]?.table
    val firstEvent = indexOfFirst { it.target() == "event" && it.fields["place"] != null }
    if (firstEvent < 0) return this

    // 只移动事件之后的场所操作，已按顺序输出的记录保留原编号。
    val (places, rest) = drop(firstEvent).partition { it.target() == "place" }
    val ordered = take(firstEvent).toMutableList()
    ordered.addAll(places)
    val location = lastOrNull {
        (it.id == null || it.id in current) && it.target() == null &&
            (it.path ?: current[it.id]?.path)?.memoryPath() == "我/当前位置"
    }?.content
    // 仅补建本批当前位置和事件共同指明的场所，不重复创建未被召回的旧场所。
    if (!location.isNullOrBlank() && !memoryId.matches(location) &&
        rest.any { it.target() == "event" && it.fields["place"] == location } &&
        prior.none { it.table == "place" && it.fields["name"] == location } &&
        ordered.none { it.target() == "place" && it.fields["name"] == location }) {
        ordered.add(Change(null, null, table = "place", fields = mapOf("name" to location)))
    }
    ordered.addAll(rest)
    return ordered
}

internal class MemoryLog(
    private val chat: Int, private val writer: StorageWriter?, rows: List<MemoryRow> = emptyList(), private val offset: Int = 0
) {
    private val lock = Mutex()
    private val batches = mutableMapOf<Pair<Int, String>, Mutex>()
    fun batchLock(branch: Int, plugin: String) = batches.getOrPut(branch to plugin) { Mutex() }
    private val operations = rows.toMutableStateList()
    val lastSequence get() = operations.lastOrNull()?.sequence ?: offset
    fun draft() = MemoryDraft(MemoryLog(chat, null, offset = lastSequence))
    fun copyTo(target: Int) = MemoryLog(target, writer, operations.map { it.copy(chat = target) })

    private val byNode by derivedStateOf { operations.groupBy { it.message } }
    private data class Move(val sourcePath: String?, val target: String, val sequence: Int)

    private class Snapshot(
        val rows: List<MemoryRow>, val byId: Map<String, MemoryEntry>, val paths: Map<String, Fact>,
        val schemas: Map<String, MemorySchema>, val moves: Map<String, Move>
    ) {
        val entries = byId.values.filter { it.fact.isCurrent(paths) }
        val facts = entries.map { it.fact }

        fun read(mapped: Boolean): List<MemoryEntry> {
            if (!mapped) return entries
            return entries.map { entry ->
                val fact = entry.fact.read(mapped, schemas)
                if (fact === entry.fact) entry else entry.copy(fact = fact)
            }
        }
    }
    @Volatile private var snapshot: Snapshot? = null

    fun at(path: List<ChatMessage>, version: Int = 0): List<Fact> = replay(path, version)?.facts.orEmpty()

    fun position(conversation: Conversation, branch: Branch = conversation.active, at: Int = if (branch == conversation.active) conversation.messages.size else branch.messages.size): MemoryPosition {
        require(conversation.id == chat && branch in conversation.branches && at in 0..branch.messages.size)
        val path = branch.messages.take(at)
        val references = if (path.isEmpty()) 0 else conversation.branches.count {
            it.memoryVersion == branch.memoryVersion && it.messages.getOrNull(at - 1)?.id == path.last().id
        }
        val state = replay(path, branch.memoryVersion)
        val mapped = conversation.role.inventoryPath.isNotEmpty()
        return MemoryPosition(path, references, state?.read(mapped).orEmpty(),
            branch.summaries.filter { it.at <= at },
            state?.schemas ?: memorySchemas, branch.memoryVersion, lastSequence, mapped)
    }

    fun history(position: MemoryPosition): MemoryHistory {
        val revisions = mutableListOf<MemoryRevision>()
        replay(position.path, position.version, position.sequence, revisions, position.mapped)
        return MemoryHistory(position, revisions)
    }

    suspend fun restore(chat: Conversation, history: MemoryHistory, revision: MemoryRevision): Boolean {
        val position = history.position
        val fact = revision.after ?: return false
        val key = fact.uniquePath ?: return false
        if (revision !in history.revisions || position != position(chat)) return false
        if (position.entries.any { it.fact.uniquePath == key && it.fact.content == fact.content }) return false
        return append(position.path, listOf(Change(null, fact.content, fact.path)), version = position.version,
            expectedSequence = position.sequence, restore = revision)
    }

    fun sources(context: MessageContext) = replay(context.path, context.memoryVersion)?.entries.orEmpty()
        .flatMap { it.dependencies + it.evidence }

    fun available(context: MessageContext) = availableEntries(context).map { it.fact }

    fun availableEntries(context: MessageContext, path: List<ChatMessage> = context.path): List<MemoryEntry> {
        val state = replay(path, context.memoryVersion) ?: return emptyList()
        return state.read(!context.input.role?.inventoryPath.isNullOrEmpty()).filter { entry ->
            context.allows(entry.evidence) && entry.dependencies.all(context::allows)
        }
    }

    private fun replay(
        path: List<ChatMessage>, version: Int, through: Int = lastSequence,
        revisions: MutableList<MemoryRevision>? = null, mapped: Boolean = false
    ): Snapshot? {
        if (operations.isEmpty()) return null
        val index = byNode
        val rows = buildList<MemoryRow> {
            for (message in path) {
                index[message.id]?.filterTo(this) {
                    it.sequence <= through && it.memoryVersion == version && it.revision == message.contentRevision
                }
            }
        }
        if (rows.isEmpty()) return null
        // 迟到的操作可能插入共同祖先，只复用顺序完全相同的前缀。
        val prior = if (revisions != null) null else snapshot?.takeIf {
            it.rows.size <= rows.size && rows.subList(0, it.rows.size) == it.rows
        }
        val start = prior?.rows?.size ?: 0
        if (prior != null && start == rows.size) return prior
        val schemas = (prior?.schemas ?: memorySchemas).toMutableMap()
        val facts = prior?.byId.orEmpty().toMutableMap()
        val paths = prior?.paths.orEmpty().toMutableMap()
        val moves = prior?.moves.orEmpty().toMutableMap()
        // 回看时插入的移动只影响此前已写下的操作，之后的编辑已经使用新目录对应的 ID。
        fun moved(id: String, sequence: Int) = moves[id]?.takeIf { sequence < it.sequence }
        fun unlink(entry: MemoryEntry?) {
            val key = entry?.fact?.uniquePath ?: return
            if (paths[key]?.id == entry.fact.id) paths.remove(key)
        }
        fun Fact.inHistory(): Fact {
            if (table != "event") return read(mapped, schemas)
            val name = facts[fields["place"]]?.fact?.fields?.get("name") ?: return this
            return copy(content = schemas.getValue("event").describe(fields + ("place" to name)))
        }
        val positions = path.indices.associateBy { path[it].id }
        for (i in start until rows.size) {
            val row = rows[i]
            val data = row.details?.let { Json.parseToJsonElement(it).jsonObject }
            // 共享消息复制后有独立的日志主键，事实 ID 和目录移动仍按最初的写入顺序回放。
            val sequence = data?.get("originalSequence")?.jsonPrimitive?.int ?: row.sequence
            val move = moved(row.fact, sequence)
            // 新增和恢复跟随目录。回看时旧 ID 可能已被移到其他目录。
            val add = data != null && (data["add"] == JsonPrimitive(true) || "restoredFrom" in data)
            val id = if (add) {
                val key = data.getValue("path").jsonPrimitive.content.memoryPath()
                paths[key]?.id ?: if (row.fact in facts) "M$sequence" else row.fact
            } else move?.target ?: row.fact
            val at = positions.getValue(row.message) + 1
            val source = MemorySource.read(data)
            val manual = data?.get("manual") == JsonPrimitive(true)
            val from = data?.get("moveFrom")?.jsonPrimitive?.content?.let { moved(it, sequence)?.target ?: it }
            val previous = facts[from ?: id]
            val before = previous?.fact?.takeIf { revisions != null && it.isCurrent(paths) }
            var replaced: Fact? = null
            if (row.content == null) {
                unlink(facts.remove(id))
                if (before == null) continue
            } else {
                // 同路径新增自带完整正文，最早的消息被编辑后仍可独立生效。
                if (previous == null && !add && id != "M$sequence") continue
                val change = readChange(id, row.content, data).let {
                    // 更新正文时重复传入原路径，不代表要求把记录移回去。
                    if (!add && move != null && it.path?.memoryPath() == move.sourcePath) it.copy(path = null) else it
                }
                val fact = change.applyTo(previous?.fact, id, row.message, row.time, schemas)
                if (revisions != null) replaced = paths[fact.uniquePath]?.takeUnless { it.id == before?.id }
                if (from != null && from != id) {
                    unlink(facts.remove(from))
                    for (entry in moves.entries) if (entry.value.target == from) entry.setValue(entry.value.copy(target = id))
                }
                if (add && move != null) {
                    // 旧目录重新新增后，当时对它的后续编辑跟随这条新记录。
                    moves[row.fact] = move.copy(target = id)
                } else if (previous != null && previous.fact.table == null && previous.fact.uniquePath != fact.uniquePath) {
                    moves[previous.fact.id] = Move(previous.fact.uniquePath, id, sequence)
                }
                val current = paths[fact.uniquePath]
                if (source != null && from == null && current?.id == id && current.content == fact.content) continue
                unlink(facts[id])
                fact.uniquePath?.let {
                    paths[it] = fact
                    // 最近记忆按写入顺序召回，同路径更新保留 ID 并排到末尾。
                    facts.remove(id)
                }
                val dependencies = data?.get("origins")?.jsonArray?.map { MemorySource.fromJson(it.jsonObject) }
                    ?: if (previous != null && (fact.table != null || change.content == null))
                        previous.dependencies + listOfNotNull(previous.source) else emptyList()
                // 只累计此路径上确认过的持有人，最后一件物品转交后仍可查看空背包。
                val owners = previous?.itemOwners.orEmpty()
                val owner = fact.itemOwner
                facts[id] = MemoryEntry(fact, at, source, manual, dependencies,
                    if (owner == null || owner in owners) owners else owners + owner)
            }
            if (revisions != null) {
                val after = facts[id]
                val old = (before ?: replaced)?.inHistory()
                val new = after?.fact?.inHistory()
                if (mapped && old?.table == "item" && new != null && old.path == new.path && old.fields == new.fields) continue
                val origins = if (after?.fact?.uniquePath == null) emptyList() else after.dependencies + after.evidence
                revisions.add(MemoryRevision(sequence, at, manual, source, old, new,
                    replaced?.takeIf { before != null }, data?.get("restoredFrom")?.jsonPrimitive?.int, origins))
            }
        }
        if (revisions != null) return null
        return Snapshot(rows, facts, paths, schemas, moves).also { snapshot = it }
    }

    suspend fun remapMessages(change: MessageDeletion, commit: suspend (List<MemoryRow>) -> Boolean): Boolean =
        lock.withLock {
            if (change.copies.isEmpty() || operations.isEmpty()) return@withLock commit(emptyList())
            var next = lastSequence
            val rows = operations.mapNotNull { row ->
                val copy = change.copies[row.message] ?: return@mapNotNull null
                if (row.revision != copy.contentRevision) return@mapNotNull null
                val data = row.details?.let { Json.parseToJsonElement(it).jsonObject } ?: return@mapNotNull null
                val source = MemorySource.read(data)?.afterDeletion(change.prefix)
                if (source == null && data["manual"] != JsonPrimitive(true)) return@mapNotNull null
                val shared = row.message !in change.orphans
                val details = buildJsonObject {
                    for ((key, value) in data) put(key, value)
                    if (shared && "originalSequence" !in data) put("originalSequence", row.sequence)
                    if (source != null) put("source", source.json())
                    data["origins"]?.jsonArray?.let { origins ->
                        putJsonArray("origins") {
                            for (origin in origins) {
                                val shifted = MemorySource.fromJson(origin.jsonObject).afterDeletion(change.prefix)
                                if (shifted != null) add(shifted.json())
                            }
                        }
                    }
                }
                row.copy(sequence = if (shared) ++next else row.sequence, message = copy.id, details = details.toString())
            }
            if (!commit(rows)) return@withLock false
            val moved = rows.associateBy { it.sequence }
            val last = lastSequence
            for (i in operations.indices) moved[operations[i].sequence]?.let { operations[i] = it }
            operations.addAll(rows.filter { it.sequence > last })
            true
        }

    // 重建期间只写临时日志。记录、整理进度和分支指向在同一事务中切换。
    suspend fun switchVersion(
        conversation: Conversation, branch: Branch, draft: MemoryDraft?,
        updateProgress: (List<NativeRow>, String?) -> Unit
    ) = lock.withLock {
        val old = branch.memoryVersion
        val backup = branch.previousMemoryVersion
        val branches = conversation.branches
        if (draft != null && draft.log.offset != lastSequence) throw ChatFailure("记忆已变化，请重试")
        val next = if (draft == null) backup ?: return@withLock else
            branches.maxOf { maxOf(it.memoryVersion, it.previousMemoryVersion ?: 0) } + 1
        val previous = if (draft == null) null else old
        val rows = draft?.log?.operations.orEmpty().map { it.copy(memoryVersion = next) }
        val progress = draft?.progress.orEmpty().map { it.copy(plugin = progressPrefix(next) + it.plugin) }
        // 仍被其他分支使用或可恢复的版本必须保留。
        val retired = (if (draft == null) old else backup)?.takeIf { version ->
            version != 0 && branches.none { it !== branch && (it.memoryVersion == version || it.previousMemoryVersion == version) }
        }
        withContext(NonCancellable) {
            val saved = writer?.commit {
                val dao = nativeData()
                if (rows.isNotEmpty()) dao.append(rows)
                for (row in progress) dao.put(row)
                check(dao.switchMemory(chat, branch.id, next, previous) == 1)
                if (retired != null) {
                    dao.deleteVersion(chat, retired)
                    dao.deleteProgress(chat, progressPrefix(retired))
                }
            } != false
            if (!saved) throw ChatFailure("长期记忆保存失败，请检查本地存储")
            if (retired != null) operations.removeAll { it.memoryVersion == retired }
            operations.addAll(rows)
            updateProgress(progress, retired?.let(::progressPrefix))
            branch.previousMemoryVersion = previous
            branch.memoryVersion = next
        }
    }

    suspend fun append(
        path: List<ChatMessage>, changes: List<Change>, progress: NativeRow? = null,
        evidence: MemorySource? = null, expected: List<Fact>? = null, mapped: Boolean = false, version: Int = 0,
        expectedSequence: Int? = null, restore: MemoryRevision? = null
    ): Boolean = lock.withLock {
        val source = path.lastOrNull() ?: return@withLock false
        if (changes.isEmpty() && progress == null) return@withLock true
        val time = Clock.System.now().toEpochMilliseconds()
        var index = lastSequence
        if (expected == null && expectedSequence != null && index != expectedSequence) return@withLock false
        // 未召回的路径也可能在提取期间被修改或遗忘，仅在有并发写入时回放提取前的状态。
        val before = if (expectedSequence != null && expectedSequence < index && changes.isNotEmpty())
            replay(path, version, expectedSequence)?.paths.orEmpty() else null
        val prior = if (changes.isEmpty()) null else replay(path, version)
        val current = prior?.read(mapped).orEmpty().associateTo(mutableMapOf()) { it.fact.id to it.fact }
        // 并发提取按剧情先后更新同一目录，手动修正、遗忘和同轮重写仍以已保存的结果为准。
        fun earlierTurn(key: String): Fact? {
            if (evidence == null || before == null) return null
            val fact = prior?.paths?.get(key) ?: return null
            val old = before[key]
            if (old != null && old.id != fact.id) return null
            val entry = prior.byId.getValue(fact.id)
            return fact.takeIf { entry.source != null && entry.recordedAt < path.size }
        }
        // 在整批操作开始前排除提取期间被修改或遗忘的条目，同一批内可以继续更新和引用。
        if (expected != null) current.values.retainAll(expected.mapTo(mutableSetOf()) { fact ->
            val key = fact.uniquePath
            if (key != null && before?.get(key) == fact) earlierTurn(key) ?: fact else fact
        })
        val stalePaths = buildSet<String> {
            for (fact in expected.orEmpty()) if (fact.id !in current) {
                fact.uniquePath?.let(::add)
                prior?.byId?.get(fact.id)?.fact?.uniquePath?.let(::add)
            }
        }
        val paths = prior?.paths.orEmpty().toMutableMap()
        val schemas = (prior?.schemas ?: memorySchemas).toMutableMap()
        val rows = changes.placesFirst(current, prior?.facts.orEmpty()).mapNotNull { change ->
            val original = current[change.id]
            if (change.id != null && original == null) return@mapNotNull null
            // 同路径新增也要命中未召回的旧记录。移动到已有路径时沿用目标 ID。
            val key = if (original?.table == null && change.table == null) change.path?.memoryPath() else null
            if (key in stalePaths) return@mapNotNull null
            if (key != null && before != null && before[key] != prior?.paths?.get(key) && earlierTurn(key) == null) return@mapNotNull null
            val target = paths[key]
            val moving = original?.takeIf { target != null && it.id != target.id }
            val previous = target ?: original
            val id = previous?.id ?: "M${index + 1}"
            val schema = schemas[previous?.table ?: change.table]
            var resolved = when {
                target != null -> Change(id, change.content, target.path)
                schema == null || change.forget -> change
                else -> schema.resolve(change, index + 1)
            }
            if (mapped && resolved.table == "item") resolved = resolved.copy(fields = resolved.fields - inventoryFields)
            val place = resolved.fields["place"]
            if (resolved.table == "event" && place != null) {
                // 未召回的同名场所也会造成歧义，明确的 ID 始终优先。
                val target = current.values.resolvePlace(place)?.takeIf { candidate ->
                    candidate.id == place || prior?.facts.orEmpty().none {
                        it.table == "place" && it.fields["name"] == place && it.id !in current
                    }
                }
                // 明确改了地点却无法定位时，不能让事件继续挂在旧场所。
                resolved = resolved.copy(fields = resolved.fields + ("place" to target?.id))
            }
            val content = if (change.forget) {
                current.remove(id)
                previous?.uniquePath?.let(paths::remove)
                null
            } else {
                if (change.table != null && schema == null) return@mapNotNull null
                val fact = resolved.applyTo(moving ?: previous, id, source.id, time, schemas)
                if (fact.content.isBlank()) return@mapNotNull null
                // 较早的提取可能尚未返回。跨轮写回原值也要保留，回放时再跳过连续相同的正文。
                val laterWrite = evidence != null && resolved.content != null && fact.uniquePath != null && previous?.message != source.id
                if (!laterWrite && moving == null && previous?.copy(message = source.id, time = time) == fact) return@mapNotNull null
                if (moving != null) {
                    current.remove(moving.id)
                    moving.uniquePath?.let(paths::remove)
                }
                previous?.uniquePath?.let(paths::remove)
                fact.uniquePath?.let { paths[it] = fact }
                current[id] = fact
                resolved.content.orEmpty()
            }
            val details = buildJsonObject {
                if (evidence == null) put("manual", true) else put("source", evidence.json())
                if (target != null && change.id == null) put("add", true)
                if (moving != null) put("moveFrom", moving.id)
                if (restore != null) {
                    put("restoredFrom", restore.sequence)
                    putJsonArray("origins") { restore.origins.distinct().forEach { add(it.json()) } }
                }
                resolved.writeDetails(this)
            }.toString()
            MemoryRow(chat, ++index, source.id, source.contentRevision, id, content, time, details, version)
        }
        if (rows.isEmpty() && progress == null) return@withLock true
        // 写入入队后不会随面板关闭而取消，持锁等到序号和数据库一致。
        withContext(NonCancellable) {
            val saved = writer?.commit {
                if (rows.isNotEmpty()) nativeData().append(rows)
                if (progress != null) nativeData().put(progress)
            } != false
            if (saved) operations.addAll(rows)
            saved
        }
    }
}
