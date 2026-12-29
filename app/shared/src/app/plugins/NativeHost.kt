package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.mutableStateMapOf
import io.github.kineks0_0.luminaweave.app.plugins.memory.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.summary.recent
import io.github.kineks0_0.luminaweave.domain.summary.SummaryHistory
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal class NativeHost(
    private val plugins: DeveloperPlugins, private val store: ChatStore?,
    private val chats: List<Conversation>, private val scope: CoroutineScope
) : ReplyExtensions {
    // Compose 按整张表跟踪读取。提取进度每轮都写，不能让它使所有插件设置失效。
    private val pluginSettings = mutableStateMapOf<Triple<Int, String, String>, String>()
    private val memoryProgress = mutableStateMapOf<Triple<Int, String, String>, String>()
    private val tables = listOf(pluginSettings, memoryProgress)
    private fun values(key: String) =
        if (key.startsWith("extracted:") || key.startsWith("batch:")) memoryProgress else pluginSettings

    private fun load(row: NativeRow) {
        values(row.name)[Triple(row.chat, row.plugin, row.name)] = row.value
    }

    private val logs = ConcurrentHashMap<Int, MemoryLog>()
    val providers get() = plugins.installed.filter { it.native is MemoryPlugin && it.enabled }
    private val memoryKey = LongTermMemory.id

    fun storage(plugin: String, chat: Int = 0) = object : PluginStorage {
        override val cache by lazy { plugins.cache(plugin, chat) }
        override fun get(key: String) = values(key)[Triple(chat, plugin, key)]
        override fun put(key: String, value: String) {
            val row = NativeRow(chat, plugin, key, value)
            load(row)
            store?.writer?.enqueue { nativeData().put(row) }
        }
    }

    fun session(plugin: NativePlugin, chat: Conversation, branch: Branch, path: List<ChatMessage>,
                memory: MemoryLog = log(chat)) = object : PluginSession {
        override val chatId = chat.id
        override val branchId = branch.id
        override val storage = this@NativeHost.storage(plugin.id, chat.id)
        override val size = path.size
        override val inventoryMapped = chat.role.inventoryPath.isNotEmpty()
        override val locationMapped = chat.role.locationPath.isNotEmpty()
        private val source by lazy { chat.messageContext(path, branch) }
        override fun message(index: Int) = path[index].let {
            Message(it.id, it.contentRevision, it.fromUser, it.text, it.pluginFields(plugin.id))
        }
        override fun message(index: Int, stage: MessageStage) = path[index].let {
            Message(it.id, it.contentRevision, it.fromUser, source.text(index, stage), it.pluginFields(plugin.id))
        }
        override fun context(recent: Int) = chat.messageContext(branch.messages.take(size), branch).recent(recent)
        private val position by lazy { memory.position(chat, branch, size) }
        override fun table(id: String, at: Int, where: Map<String, String>): MemoryTable? {
            if (!plugin.canReadMemory || plugin.id !in plugins.enabledNative(chat) || provider(chat) == null || at !in 0..size) return null
            return (if (at == size) position else memory.position(chat, branch, at)).table(id, where)
        }
        override suspend fun generateSummaries(recent: Int) = chat.memory.messages.generate(branch, path, recent) {
            plugin.canGenerateSummaries && plugin.id in plugins.enabledNative(chat)
        }
    }

    fun restore(saved: ChatStore.Saved) {
        tables.forEach { it.clear() }
        logs.clear()
        addSavedData(saved.nativeSettings, saved.operations)
    }

    fun addSavedData(settings: List<NativeRow>, operations: List<MemoryRow>) {
        settings.forEach(::load)
        for ((id, rows) in operations.groupBy { it.chat }) logs[id] = MemoryLog(id, store?.writer, rows)
    }

    fun copyChat(source: Int, target: Int) {
        for (values in tables) for ((key, value) in values.filterKeys { it.first == source }) {
            values[Triple(target, key.second, key.third)] = value
        }
        logs[source]?.let { logs[target] = it.copyTo(target) }
    }

    fun forget(chat: Int) {
        logs.remove(chat)
        for (values in tables) values.keys.removeAll { it.first == chat }
    }

    fun log(chat: Conversation) = logs.getOrPut(chat.id) { MemoryLog(chat.id, store?.writer) }
    fun selection(chat: Int) = storage(memoryKey, chat).get("provider") ?: if (chat == 0) memoryKey else ""
    fun select(chat: Int, value: String) = storage(memoryKey, chat).put("provider", value)
    fun provider(chat: Conversation) = providers.firstOrNull {
        it.id == selection(chat.id).ifEmpty { selection(0) }
    }?.native as? MemoryPlugin

    fun mode(id: String, preset: String) = OutputMode.entries.find {
        it.name == storage(id).get("mode:$preset")
    } ?: OutputMode.Main

    fun timing(id: String, preset: String) = Timing.entries.find { it.name == storage(id).get("timing:$preset") } ?: Timing.Decide

    fun judgeMemory(id: String, preset: String) = storage(id).get("judge:$preset") != "false"

    private fun active(plugin: OutputPlugin, chat: Conversation) = when (plugin) {
        CardCaptions -> chat.markdownPlugin?.id == plugin.id && chat.markdownPlugin?.language == "openui-lang"
        is MemoryPlugin -> provider(chat) === plugin
        is ChatPlugin -> plugins.selected(chat)?.plugin?.native === plugin
        else -> plugin.id in plugins.enabledNative(chat)
    }

    fun outputModel(chat: Conversation, plugin: OutputPlugin, preset: String = chat.preset.id) =
        chat.library.fastModel(chat.id, storage(plugin.id).get("model:$preset")?.ifEmpty { null })

    override fun memorySources(chat: Conversation, context: MessageContext) =
        if (provider(chat) == null) emptyList() else log(chat).sources(context)

    override fun lookup(chat: Conversation, branch: Branch, path: List<ChatMessage>, terms: Set<String>, turn: String): List<Fact> {
        val memory = provider(chat) ?: return emptyList()
        val available = log(chat).available(chat.messageContext(path, branch, turn))
        val direct = available.filter { fact -> terms.any { fact.content.contains(it, ignoreCase = true) || fact.path.contains(it, ignoreCase = true) } }
        val places = direct.filter { it.table == "place" }.map { it.id }
        val matches = direct + available.filter { it.table == "event" && it.fields["place"] in places }
        return memory.recall(session(memory, chat, branch, path), matches, terms.joinToString(" "))
    }

    override fun plan(chat: Conversation, branch: Branch, path: List<ChatMessage>, query: String, preset: String,
                      summary: Boolean, assistance: ChatAssistance?, includeUI: Boolean, history: SummaryHistory?,
                      trace: RecallTrace?): ReplyOutput {
        val memory = provider(chat)
        val context = history?.context ?: chat.messageContext(path, branch, query)
        val entries = if (memory == null) emptyList() else log(chat).availableEntries(context, path)
        val available = entries.map { it.fact }
        val here = if (summary) null else chat.currentPlace(branch, context, available, query)
        val recent = if (available.isEmpty()) "" else ((path.size - 3).coerceAtLeast(0) until path.size).joinToString("\n", transform = context::compact)
        val location = here?.fields?.get("name")
        val topic = listOfNotNull(query, location, recent.takeLast(320)).joinToString("\n")
        val recalled = if (trace != null && memory === LongTermMemory)
            trace.select(entries, available, topic, query, location)
        else memory?.recall(session(memory, chat, branch, path), available, topic).orEmpty()
        val additions = assistance?.facts.orEmpty().filter { it in available }
        val matches = (recalled + additions).distinctBy { it.id }
        val story = history?.takeIf { !summary && memory != null && context.input.settings.history }
        val events = if (story == null) emptyMap() else entries.sceneEvents(matches)
        val facts = matches.filterNot { fact ->
            val reason = events[fact.id]?.let { story?.includedIn(it) } ?: return@filterNot false
            trace?.inHistory?.put(fact.id, reason)
            true
        }
        val excerpts = story?.excerpts(query, here, matches, events.values, assistance?.memoryTerms.orEmpty(),
            trace?.excerpts).orEmpty()
        val presetSettings = chat.library.presets.find { it.id == preset }?.let { chat.library.settingsFor(it) }
        val enabled = presetSettings?.blocks?.none { it.type == BlockType.Format && !it.enabled } != false
        val listeners = nativePlugins.values.filterIsInstance<OutputPlugin>().filter { active(it, chat) }
        val fields = buildList {
            if (enabled && includeUI && !summary && active(CardCaptions, chat) && mode(CardCaptions.id, preset) == OutputMode.Main) {
                add(FieldRequest(CardCaptions, CardCaptions.field, OutputMode.Main))
            }
            for (plugin in listeners) {
                if (!enabled) continue
                val mode = mode(plugin.id, preset)
                if (mode == OutputMode.Off) continue
                val timing = if (plugin is MemoryPlugin) timing(plugin.id, preset) else null
                if (summary != (timing == Timing.Summary)) continue
                val independent = timing == Timing.Turn || timing == Timing.Periodic || mode == OutputMode.Independent
                val decision = !independent && timing == Timing.Decide && judgeMemory(plugin.id, preset)
                val model = outputModel(chat, plugin, preset)
                val service = model?.let { chat.library.services[it.serviceId] }
                for (field in plugin.fields(session(plugin, chat, branch, path), query)) {
                    add(FieldRequest(plugin, field, if (independent) OutputMode.Independent else mode,
                        model, service, decision, if (plugin is MemoryPlugin) facts else emptyList(), mode, timing,
                        memorySequence = if (plugin is MemoryPlugin) log(chat).lastSequence else null,
                        separateJudge = decision && chat.library.separateJudge(TaskModel.Memory),
                        reminder = if (timing == Timing.Decide || timing == Timing.Turn) assistance?.reminder.orEmpty() else ""))
                }
            }
        }
        return ReplyOutput(fields, if (summary) emptyList() else facts, if (summary) emptyList() else listeners, preset, excerpts = excerpts)
    }

    override fun extensions(chat: Conversation, plan: ReplyOutput, blocks: Map<String, JsonObject>, revision: Int) = buildMap {
        if (plan.preset != chat.preset.id || chat.library.settingsFor(chat.preset).blocks.any {
                it.type == BlockType.Format && !it.enabled
            }) return@buildMap
        for (request in plan.main) {
            val plugin = request.plugin
            if (plugin is MemoryPlugin || !active(plugin, chat) || mode(plugin.id, chat.preset.id) != OutputMode.Main) continue
            val data = blocks[request.id] ?: continue
            val value = runCatching { plugin.receive(request.field, data) }.getOrNull() ?: continue
            put("plugin:${request.id}", MessageExtension(revision, value.toString()))
        }
    }

    suspend fun remapMemory(
        chat: Conversation, change: MessageDeletion, commit: suspend (List<MemoryRow>, List<NativeRow>) -> Boolean
    ) = log(chat).remapMessages(change) { rows ->
        if (change.copies.isEmpty()) return@remapMessages commit(rows, emptyList())
        val offsets = change.copies.keys.withIndex().associate { it.value to it.index }
        val progress = buildList {
            for ((key, versions) in memoryProgress) {
                val (owner, plugin, name) = key
                if (owner != chat.id) continue
                val batch = name.substringBefore('/')
                val id = batch.substringAfterLast(':').toIntOrNull() ?: continue
                val copy = change.copies[id] ?: continue
                // 版本从批末倒排。跨过删除点的批次需重新提取，完整保留的批次沿用进度。
                if (versions.count { it == ',' } > offsets.getValue(id)) continue
                val next = batch.substringBeforeLast(':') + ":" + copy.id + name.drop(batch.length)
                add(NativeRow(owner, plugin, next, versions))
            }
        }
        if (!commit(rows, progress)) return@remapMessages false
        progress.forEach(::load)
        true
    }

    internal suspend fun switchMemory(chat: Conversation, branch: Branch, draft: MemoryDraft?) {
        log(chat).switchVersion(chat, branch, draft) { rows, retired ->
            if (retired != null) memoryProgress.keys.removeAll { it.first == chat.id && it.second.startsWith(retired) }
            rows.forEach(::load)
        }
    }

    internal suspend fun saveMemory(
        chat: Conversation, context: MessageContext, request: FieldRequest, range: IntRange, value: JsonObject,
        draft: MemoryDraft? = null
    ) {
        val plugin = request.plugin as MemoryPlugin
        val visible = request.facts.mapTo(mutableSetOf()) { it.id }
        val changes = plugin.changes(value, visible).filter { it.id == null || it.id in visible }
        val source = context.path[range.last]
        val key = if (request.timing == Timing.Periodic) batchKey(chat.preset.id, source, request.field.key)
            else extractionKey(source)
        val owner = progressPrefix(context.memoryVersion) + plugin.id
        val progress = if (draft == null) {
            NativeRow(chat.id, owner, key, storage(owner, chat.id).checkedVersions(key, context.path, range))
        } else NativeRow(chat.id, plugin.id, key, range.reversed().joinToString(",") { context.path[it].contentRevision.toString() })
        val target = draft?.log ?: log(chat)
        if (!target.append(context.path.subList(0, range.last + 1), changes, progress, context.source(range),
                request.facts, mapped = chat.role.inventoryPath.isNotEmpty(), version = context.memoryVersion,
                expectedSequence = request.memorySequence)) {
            throw ChatFailure("长期记忆保存失败，请检查本地存储")
        }
        if (draft == null) load(progress)
        else draft.progress.add(progress)
    }

    override fun completed(chat: Conversation, branch: Branch, path: List<ChatMessage>, plan: ReplyOutput,
                           blocks: Map<String, JsonObject>, client: ChatClient) {
        if (path.isEmpty()) return
        for (plugin in plan.listeners) if (active(plugin, chat)) scope.launch {
            try {
                plugin.completed(session(plugin, chat, branch, path))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.write(plugin.name, e.message ?: "回复事件处理失败", "ERROR")
            }
        }
        if (plan.fields.isEmpty()) return
        val preset = plan.preset
        val version = branch.memoryVersion
        fun valid(request: FieldRequest, range: IntRange) = chat in chats && branch in chat.branches &&
            range.all { index ->
                val current = branch.messages.getOrNull(index)
                current?.id == path[index].id && current.contentRevision == path[index].contentRevision
            } &&
            active(request.plugin, chat) && chat.preset.id == preset &&
            (request.plugin !is MemoryPlugin || version == branch.memoryVersion) &&
            chat.library.settingsFor(chat.preset).blocks.none { it.type == BlockType.Format && !it.enabled } &&
            mode(request.plugin.id, preset) == request.configuredMode &&
            (request.plugin !is MemoryPlugin || request.timing == timing(request.plugin.id, preset)) &&
            (!request.decision || judgeMemory(request.plugin.id, preset))

        val context by lazy { chat.messageContext(path, branch) }
        suspend fun deliver(request: FieldRequest, range: IntRange, data: JsonObject): Boolean {
            if (!valid(request, range)) return false
            val plugin = request.plugin
            val source = path[range.last]
            val value = runCatching { plugin.receive(request.field, data) }.getOrNull() ?: return false
            if (plugin is MemoryPlugin) {
                return try {
                    saveMemory(chat, context, request, range, value)
                    true
                } catch (e: ChatFailure) {
                    if (chat.active == branch) chat.notice = e.hint
                    false
                }
            }
            return chat.saveExtension(source.id, "plugin:${request.id}", MessageExtension(source.contentRevision, value.toString()))
        }

        scope.launch {
            val tasks = mutableListOf<ModelTask>()
            val periodic = mutableListOf<FieldRequest>()
            for (request in plan.fields) {
                if (!valid(request, path.lastIndex..path.lastIndex)) continue
                val block = blocks[request.id]
                if (request.mode == OutputMode.Main && !request.decision) {
                    if (block != null && request.plugin is MemoryPlugin) {
                        val start = if (path.getOrNull(path.lastIndex - 1)?.fromUser == true) path.lastIndex - 1 else path.lastIndex
                        deliver(request, plan.summaryRange ?: (start until path.size), block)
                    }
                    continue
                }
                if (request.separateJudge) {
                    val turn = context.modelPath.takeLast(2).filter { it.text.isNotBlank() }
                    if (turn.isEmpty()) continue
                    val context = buildJsonObject {
                        put("已有记忆", request.facts.context())
                        if (request.reminder.isNotBlank()) put("待核实", request.reminder)
                        put("本轮对话", turn.joinToString("\n") { it.text })
                    }
                    val task = DecisionTask(context, buildJsonObject {
                        put("extract", yesNo(request.declaration.instruction))
                    })
                    val range = (path.size - 2).coerceAtLeast(0)..path.lastIndex
                    val result = client.decide(chat.library, chat.id, TaskModel.Memory, task) { valid(request, range) }
                    if (result == null || !valid(request, range)) continue
                    if (!result.yes("extract")) {
                        storage(progressPrefix(version) + request.plugin.id, chat.id).markChecked(path, range)
                        continue
                    }
                } else if (request.decision && block?.get("extract") != JsonPrimitive(true)) {
                    if (block?.get("extract") == JsonPrimitive(false))
                        storage(progressPrefix(version) + request.plugin.id, chat.id).markChecked(path, (path.size - 2).coerceAtLeast(0)..path.lastIndex)
                    continue
                }
                val model = request.model ?: continue
                if (request.service?.needsKey != false || chat.library.configs[model.id] != model ||
                    chat.library.services[model.serviceId] != request.service) continue
                if (request.timing == Timing.Periodic) periodic.add(request)
                else {
                    val start = (path.size - request.field.history.coerceAtLeast(1)).coerceAtLeast(0)
                    val range = plan.summaryRange ?: (start until path.size)
                    if (range.any { context.compact(it).isNotBlank() }) tasks.add(request.task(context.modelPath, range))
                }
            }
            var tracked = false
            suspend fun send(batch: ModelTask? = null): Boolean {
                if (batch != null) tasks.add(batch)
                if (tasks.isEmpty()) return false
                if (!tracked) {
                    chat.trackModelTask(coroutineContext.job)
                    tracked = true
                }
                val groups = withContext(Dispatchers.Default) {
                    groupRequests(tasks) { group ->
                        val model = checkNotNull(group.first().request.model)
                        countInput(model, group.parts()).total <= model.inputLimit
                    }
                }
                tasks.clear()
                var saved = false
                for (group in groups) {
                    val current = group.filter {
                        val request = it.request
                        val config = outputModel(chat, request.plugin, preset)
                        valid(request, it.range) && config == request.model && config != null &&
                            chat.library.services[config.serviceId] == request.service
                    }
                    val first = current.firstOrNull()?.request ?: continue
                    val result = try {
                        client.requestBlocks(current)
                    } catch (e: ChatFailure) {
                        PluginLog.write(first.plugin.name, e.hint, "ERROR")
                        continue
                    }
                    for (task in current) {
                        val data = result[task.request.id] ?: continue
                        val delivered = deliver(task.request, task.range, data)
                        if (task === batch) saved = delivered
                    }
                }
                return saved
            }

            for (request in periodic) {
                val plugin = request.plugin as MemoryPlugin
                val memory = log(chat)
                val lock = memory.batchLock(branch.id, plugin.id)
                if (lock.isLocked) send()
                lock.withLock {
                    if (!valid(request, path.lastIndex..path.lastIndex)) return@withLock
                    val progress = storage(progressPrefix(version) + plugin.id, chat.id)
                    var start = path.indexOfLast {
                        progress.get(batchKey(preset, it, request.field.key))?.substringBefore(',') == it.contentRevision.toString()
                    } + 1
                    if (start == 0) {
                        val base = progress.get("begin:$preset")
                        if (base == null) {
                            start = path.lastIndex - if (path.getOrNull(path.lastIndex - 1)?.fromUser == true) 1 else 0
                            progress.put("begin:$preset", path.getOrNull(start - 1)?.id?.toString().orEmpty())
                        } else start = path.indexOfFirst { it.id == base.toIntOrNull() } + 1
                    }
                    val interval = storage(plugin.id).get("interval:$preset")?.toIntOrNull() ?: 10
                    val checked = progress.checkedIndices(path, start)
                    if ((start until path.size).count { it !in checked && !path[it].hiddenFromPrompt } < interval) return@withLock
                    while (start < path.size) {
                        if (start in checked || context.compact(start).isBlank()) {
                            start++
                            continue
                        }
                        val before = path.subList(0, start)
                        // 手动提取过的片段不重复发送，也不跳过它之前未处理的消息。
                        val end = checked.filter { it > start }.minOrNull() ?: path.size
                        val query = (start until minOf(start + interval, end)).joinToString("\n") { context.compact(it) }
                        val facts = plugin.recall(session(plugin, chat, branch, before), memory.available(chat.messageContext(before, branch)), query)
                        val next = request.copy(facts = facts, memorySequence = memory.lastSequence)
                        val batch = withContext(Dispatchers.Default) { next.batch(context.modelPath.subList(0, end), start) }
                        if (batch == null) {
                            val hint = "第 ${start + 1} 条消息超出独立模型输入上限，已跳过该条记忆提取"
                            PluginLog.write(plugin.name, hint, "WARN")
                            if (chat.active == branch) chat.notice = hint
                            start++
                            continue
                        }
                        if (!send(batch)) break
                        start = batch.range.last + 1
                    }
                }
            }
            send()
        }
    }
}
