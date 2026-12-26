package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.sdk.PluginStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

private const val RecentMessages = 10

internal fun batchKey(preset: String, message: ChatMessage, field: String = "") =
    "batch:$preset:${message.id}" + if (field.isEmpty()) "" else "/$field"

internal fun extractionKey(message: ChatMessage) = "extracted:${message.id}"

// 从批末倒序保存消息版本，兼容旧版只记录末条版本的批次。重提较短范围时保留之前的进度。
internal fun PluginStorage.checkedVersions(key: String, path: List<ChatMessage>, range: IntRange): String {
    val versions = range.reversed().map { path[it].contentRevision.toString() }
    val earlier = get(key)?.split(',').orEmpty().drop(versions.size)
    return (versions + earlier).joinToString(",")
}

internal fun PluginStorage.markChecked(path: List<ChatMessage>, range: IntRange) {
    val key = extractionKey(path[range.last])
    put(key, checkedVersions(key, path, range))
}

internal fun PluginStorage.checkedIndices(path: List<ChatMessage>, from: Int = 0, preset: String? = null): MutableSet<Int> {
    val done = mutableSetOf<Int>()
    fun read(end: Int, key: String) {
        val versions = get(key)?.split(',') ?: return
        for ((offset, revision) in versions.withIndex()) {
            val index = end - offset
            if (index < from) break
            if (path[index].contentRevision == revision.toIntOrNull()) done.add(index)
        }
    }
    for (i in from until path.size) {
        read(i, extractionKey(path[i]))
        if (preset != null) read(i, batchKey(preset, path[i]))
    }
    return done
}

/** 分支共用段沿用已有进度。旧记录只有写入时的来源范围。 */
internal fun NativeHost.pendingExtraction(chat: Conversation, position: MemoryPosition): IntRange? {
    val plugin = provider(chat) ?: return null
    val path = position.path
    val done = storage(plugin.id, chat.id).checkedIndices(path, preset = chat.preset.id)
    for (entry in position.entries) {
        val source = entry.source ?: continue
        for (i in source.range) {
            if (path[i].contentRevision == (source.revisions[i] ?: 0)) done.add(i)
        }
    }
    val context = chat.messageContext(path, chat.active)
    val end = context.visible.lastOrNull { it !in done && context.compact(it).isNotBlank() } ?: return null
    var start = end
    while (start > 0 && end - start + 1 < RecentMessages && start - 1 !in done) start--
    return start..end
}

internal suspend fun ChatClient.requestBlocks(tasks: List<ModelTask>): Map<String, JsonObject> {
    val first = tasks.first().request
    val output = StringBuilder()
    forTask(first.plugin.name).stream(checkNotNull(first.service), checkNotNull(first.model), tasks.parts(),
        retries = 0, onSent = {}, onText = { output.append(it) })
    currentCoroutineContext().ensureActive()
    return parseBlocks(output.toString())
}

internal suspend fun NativeHost.extractMemory(chat: Conversation, range: IntRange, client: ChatClient) = coroutineScope {
    val branch = chat.active
    val path = chat.messages.toList()
    if (chat.busy || branch.organizing != null || branch.compression?.result?.isActive == true ||
        range.isEmpty() || range.first < 0 || range.last >= path.size) return@coroutineScope
    val plugin = provider(chat) ?: return@coroutineScope
    val preset = chat.preset.id
    val memory = log(chat)
    branch.organizing = coroutineContext.job
    branch.extractionStatus = null
    var processed = 0
    try {
        val model = outputModel(chat, plugin) ?: throw ChatFailure("请先配置长期记忆提取模型或聊天模型")
        val service = chat.library.services[model.serviceId] ?: throw ChatFailure("请先配置模型服务")
        if (service.needsKey) throw ChatFailure("请在模型设置中重新填写 API 密钥")
        val context = chat.messageContext(path, branch)
        val target = path.subList(0, range.last + 1)
        val original = memory.at(target)
        fun checkCurrent() {
            if (chat.active != branch || path != chat.messages || provider(chat) !== plugin || chat.preset.id != preset ||
                chat.scripts != context.input.scripts || chat.compactBlocks != context.input.compactBlocks ||
                chat.role != context.input.role ||
                outputModel(chat, plugin) != model || chat.library.services[model.serviceId] != service)
                throw ChatFailure("对话或设置已变更，请重新提取")
        }
        memory.batchLock(branch.id, plugin.id).withLock {
            var start = range.first
            while (start <= range.last) {
                ensureActive()
                while (start <= range.last && context.compact(start).isBlank()) start++
                if (start > range.last) break
                checkCurrent()
                // 分批或过滤缩短范围时，按实际批末重新召回，复用本批已有 ID，排除后续记忆。
                var end = range.last + 1
                var batch: ModelTask
                while (true) {
                    val query = (start until minOf(start + RecentMessages, end))
                        .joinToString("\n", transform = context::compact)
                    val history = path.subList(0, end)
                    val session = session(plugin, chat, branch, history)
                    val entries = memory.availableEntries(context, history)
                    val facts = plugin.recall(session, entries.map { it.fact }, query)
                    val field = plugin.fields(session, query).singleOrNull()
                        ?: throw ChatFailure("当前长期记忆插件不支持手动提取")
                    val request = FieldRequest(plugin, field, OutputMode.Independent, model, service, facts = facts)
                    batch = withContext(Dispatchers.Default) { request.batch(context.modelPath.subList(0, end), start) }
                        ?: throw ChatFailure("第 ${start + 1} 条消息超出模型输入上限，请调整范围或更换模型")
                    if (batch.range.last + 1 == end) break
                    end = batch.range.last + 1
                }
                checkCurrent()
                if (processed == 0) chat.trackModelTask(coroutineContext.job)
                branch.extractionStatus = "正在提取${MemorySource(batch.range).label}"
                val data = client.requestBlocks(listOf(batch))[batch.request.id]
                checkCurrent()
                val value = data?.let { plugin.receive(batch.request.field, it) }
                    ?: throw ChatFailure("未收到有效的记忆提取结果，请重试")
                saveMemory(chat, context, batch.request, batch.range, value)
                processed = batch.range.last + 1
                start = processed
            }
        }
        branch.extractionStatus = when {
            processed == 0 -> "所选范围内没有可提取的消息"
            memory.at(target) != original -> "已更新长期记忆 · ${MemorySource(range).label}"
            else -> "记忆无变化 · ${MemorySource(range).label}"
        }
    } catch (e: ChatFailure) {
        branch.extractionStatus = if (processed == 0) e.hint else "已处理到第 $processed 条，${e.hint}"
    } catch (e: CancellationException) {
        branch.extractionStatus = if (processed == 0) "已停止提取" else "已停止提取，已处理到第 $processed 条"
        throw e
    } finally {
        branch.organizing = null
    }
}
