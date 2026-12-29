package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.summary.forCompression
import io.github.kineks0_0.luminaweave.plugins.*
import io.github.kineks0_0.luminaweave.sdk.*
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun ChatModel.memoryBatchLimit(first: String, second: String, vararg memories: String): Int {
    val path = listOf(ChatMessage(1, 0, true, first), ChatMessage(2, 1, false, second))
    val facts = memories.mapIndexed { index, text -> Fact("M${index + 1}", text, index + 1, 0) }
    val request = FieldRequest(LongTermMemory, LongTermMemory.fields().single(), OutputMode.Independent, this, facts = facts)
    val limit = path.indices.maxOf { countInput(this, listOf(request.task(path, it..it)).parts()).total }
    val both = request.copy(facts = emptyList()).task(path, path.indices)
    assertTrue(countInput(this, listOf(both).parts()).total > limit, "去掉旧记忆后仍应分成两批")
    return limit
}

class NativeOutputTest {
    private val model = ChatModel("test", "s", "chat", 8192, 512)
    private val service = ChatService("s", "测试", "http://localhost", "")
    private val choices = """{"choices":["等候","出发"]}"""
    private var memory = """<lw-plugin id="luminaweave.memory">{"operations":[{"op":"add","content":"周六看烟花"}]}</lw-plugin>"""
    private val novel = """<lw-plugin id="luminaweave.visual-novel">$choices</lw-plugin>"""
    private val body = "<lw-reply>晚安<UpdateVariable>_.add('x',1)</UpdateVariable></lw-reply>"
    private val calls = mutableListOf<List<PromptPart>>()
    private var answer = body + memory + novel
    private var gate: CompletableDeferred<Unit>? = null
    private var extractionGate: CompletableDeferred<Unit>? = null
    private val extractions = mutableListOf<Job>()
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            calls.add(parts)
            onSent()
            val separate = parts.last().text.startsWith("仅分析")
            if (separate) {
                extractions.add(currentCoroutineContext().job)
                extractionGate?.await()
            }
            val response = if (separate) memory + novel else answer
            response.chunked(2).forEach(onText)
            gate?.await()
            return null
        }
    }

    private suspend fun AppState.prepare(): Conversation {
        open(chats.first { it.title == "东岸来信" })
        configureModel(model.item(""), service, model)
        val plugin = plugins.enableBuiltIn("visual-novel")
        plugins.setOverride(plugin, current, true)
        plugins.select(current, SelectedView(plugin, ViewSlot.Chat))
        return current
    }

    private suspend fun until(done: () -> Boolean) = withTimeout(5000) { while (!done()) delay(10) }

    @Test fun completeExamplesMatchTheCurrentRequestAndCanBeParsed() {
        val options = FieldRequest(Galgame, Galgame.fields().single(), OutputMode.Main)
        val facts = FieldRequest(LongTermMemory, LongTermMemory.fields().single(), OutputMode.Main)
        fun sample(prompt: String) = prompt.substringAfter("完整输出示例").substringAfter('\n')
        val solo = ReplyOutput(listOf(options)).format
        val tag = """<lw-plugin id="${options.id}">"""
        assertTrue(solo.startsWith("## 格式要求\n\n1. <lw-reply>"))
        assertTrue("2. $tag：${options.field.structure}" in solo)
        assertTrue("3. 按下列顺序" in solo)
        assertTrue("4. 本轮必须依次输出 <lw-reply>、$tag" in solo)
        val prompt = ReplyOutput(listOf(options, facts)).format
        assertContains(prompt, """{"operations":[]}""")
        assertContains(prompt, "误记才 delete")
        assertContains(prompt, facts.field.instruction)
        assertTrue("5. 本轮必须依次输出 <lw-reply>、$tag、<lw-plugin id=\"${facts.id}\">" in prompt)
        val text = StringBuilder()
        val envelope = ReplyEnvelope { text.append(it) }
        envelope.append(sample(prompt))
        val blocks = envelope.finish()
        assertTrue(text.isNotBlank())
        assertEquals(listOf(options.id, facts.id), blocks.keys.toList())
        assertNotNull(Galgame.receive(options.field, blocks.getValue(options.id)))
        assertNotNull(LongTermMemory.receive(facts.field, blocks.getValue(facts.id)))
        val examples = LongTermMemory.changes(blocks.getValue(facts.id), emptySet())
        val place = examples.single { it.table == "place" }
        assertEquals("车站", place.fields["name"])
        assertEquals(place.fields["name"], examples.single { it.path == "我/当前位置" }.content)
        val example = examples.single { it.path == "我与小林/约定/看展" }
        assertEquals("我和小林约好周五去看展", example.content)
        assertEquals(mapOf("name" to "展票", "owner" to "我"), examples.single { it.table == "item" }.fields)
        assertContains(prompt, "所有操作只能用 add")
        assertContains(prompt, "更新现状，保留往事")

        val judge = facts.copy(decision = true)
        val question = ReplyOutput(listOf(judge)).format
        assertContains(question, LongTermMemory.decision.instruction)
        assertFalse("operations" in question)
        val main = sample(question)
        assertEquals(LongTermMemory.decision.example, parseBlocks(main)[facts.id])
        val independent = listOf(judge).instructions(false)
        assertContains(independent, facts.field.instruction)
        assertContains(facts.field.instruction, "同一路径只保留一条")
        assertContains(facts.field.instruction, "重要转折另记事件")
        assertFalse(LongTermMemory.decision.instruction in independent)
        assertFalse("lw-reply" in independent)
        assertTrue("1. <lw-plugin id=\"${facts.id}\">：${facts.field.structure}" in independent)
        assertEquals(facts.field.example, parseBlocks(sample(independent))[facts.id])
        val compression = ReplyOutput(listOf(facts.copy(timing = Timing.Summary))).format
        assertContains(compression, "只依据本批新剧情")
        assertContains(compression, facts.field.instruction)
        assertFalse("累计摘要" in compression)
        val summary = sample(compression)
        assertTrue(summary.startsWith("<lw-reply>"))
        assertNotEquals(summary.substringBefore("</lw-reply>"), sample(prompt).substringBefore("</lw-reply>"))
    }

    @Test fun updateExamplesUsePlaceholdersInEveryWritingMode() {
        val memory = LongTermMemory
        val plain = Fact("M18", "周六去看展", 1, 0)
        val item = Fact("M34", "展票", 2, 0, table = "item")
        val event = Fact("M51", "收到展票", 3, 0, table = "event")
        val request = FieldRequest(memory, memory.fields().single(), OutputMode.Main, facts = listOf(event, plain, item))
        val hint = memory.writeHint(request.facts)
        assertContains(hint, """"op":"update","id":"M…","content":""")
        assertContains(hint, """"op":"update","id":"M…","fields":""")
        assertFalse("fields" in memory.writeHint(listOf(plain)))
        assertFalse("content" in memory.writeHint(listOf(item)))
        assertEquals(hint, memory.writeHint(request.facts.reversed()))
        val main = ReplyOutput(listOf(request), recalled = request.facts)
        val summary = ReplyOutput(listOf(request.copy(timing = Timing.Summary)))
        for (fact in request.facts) assertContains(main.recall, "[${fact.id}]")
        for (format in listOf(main.format, summary.format, listOf(request).instructions(false))) {
            assertContains(format, hint)
            assertFalse(Regex("""\bM\d+\b""").containsMatchIn(format))
        }
        val judge = request.copy(decision = true)
        assertFalse(hint in ReplyOutput(listOf(judge)).format)
        assertContains(listOf(judge).instructions(false), hint)
    }

    @Test fun everySplitNestedLegacyMalformedAndPlain() {
        val raw = """<lw-reply>正文<lw-data>{"a":1}</lw-data></lw-reply><lw-plugin id="bad">no$memory$novel"""
        for (i in 0..raw.length) {
            val out = StringBuilder()
            val old = StructuredReply { out.append(it) }
            val envelope = ReplyEnvelope(old::append)
            envelope.append(raw.take(i))
            envelope.append(raw.drop(i))
            assertEquals(setOf(LongTermMemory.id, Galgame.id), envelope.finish().keys)
            assertEquals("""{"a":1}""", old.finish())
            assertEquals("正文", out.toString())
        }
        val plain = StringBuilder()
        val envelope = ReplyEnvelope { plain.append(it) }
        "原文<div>OK</div>".forEach { envelope.append(it.toString()) }
        assertTrue(envelope.finish().isEmpty())
        assertEquals("原文<div>OK</div>", plain.toString())
    }

    @Test fun literalPluginTagsSurviveStreamingWithAndWithoutEnvelope() {
        val text = "上文<lw-plugins>示例</lw-plugins><lw-plugin disabled>后文"
        for (wrapped in listOf(true, false)) {
            val expected = if (wrapped) text + novel else text
            val raw = (if (wrapped) "<lw-reply>$expected</lw-reply>" else expected) + memory
            for (size in 1..raw.length) {
                val out = StringBuilder()
                val envelope = ReplyEnvelope { out.append(it) }
                raw.chunked(size).forEach(envelope::append)
                assertEquals(setOf(LongTermMemory.id), envelope.finish().keys)
                assertEquals(expected, out.toString())
            }
        }
    }

    @Test fun pluginSessionReadsOnlyOwnFieldsForTheCurrentRevision() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                val host = state.plugins.native
                val keys = listOf("", "weather", "emotion")
                val fields = keys.map { FieldRequest(Galgame, Galgame.fields().single().copy(key = it), OutputMode.Main) }
                val plan = ReplyOutput(fields, preset = chat.preset.id)
                val saved = host.extensions(chat, plan, fields.associate { it.id to Json.parseToJsonElement(choices).jsonObject }, 1)
                val other = mapOf("plugin:${Galgame.id}/old" to MessageExtension(0, "old"),
                    "plugin:${Galgame.id}2/weather" to MessageExtension(1, "other"))
                val message = ChatMessage(1, 0, false, "天气", contentRevision = 1, extensions = saved + other)
                val session = host.session(Galgame, chat, chat.active, listOf(message))
                assertEquals(keys.associateWith { choices }, session.message(0).extensions)
            }
        }
    }

    @Test fun dependenciesAndGroups() {
        assertFails { dependencyOrder(mapOf("a" to setOf("b"))) }
        assertFails { dependencyOrder(mapOf("a" to setOf("b"), "b" to setOf("a"))) }
        assertTrue(nativeOrder.indexOf(MvuPlugin.id) < nativeOrder.indexOf(TavernCompatibility.id))
        fun task(plugin: OutputPlugin, key: String, group: RequestGroup, text: String = "同一轮") = ModelTask(
            FieldRequest(plugin, plugin.fields().first().copy(group = group, key = key),
                OutputMode.Independent, model, service), listOf(PromptPart("user", text)))
        val a = task(Galgame, "a", RequestGroup.Default)
        val b = task(LongTermMemory, "b", RequestGroup.Default)
        val c = task(Galgame, "c", RequestGroup.Named("art"))
        val d = task(LongTermMemory, "d", RequestGroup.Named("art"))
        val e = task(LongTermMemory, "e", RequestGroup.Separate)
        assertEquals(listOf(2, 2, 1, 1), groupRequests(listOf(a, b, c, d, e, e)) { true }.map { it.size })
        assertEquals(4, groupRequests(listOf(a, b, c, d.copy(context = emptyList()), e)) { true }.size)
        assertEquals(2, groupRequests(listOf(a, b)) { it.size <= 1 }.size)
        assertEquals(2, groupRequests(listOf(a, b.copy(request = b.request.copy(model = model.copy(id = "other"))))) { true }.size)
        assertEquals(2, listOf(a, task(Galgame, "second", RequestGroup.Default)).map { it.request.id }.distinct().size)
    }

    @Test fun lateOperationsFollowTheSourceRevisionAcrossBranches() = runBlocking {
        val log = MemoryLog(1, null)
        val base = listOf(ChatMessage(1, 0, false, "共同"))
        val a = base + ChatMessage(2, 1, false, "分支一")
        val b = base + ChatMessage(3, 1, false, "分支二")
        log.append(base, listOf(Change(null, "约定")))
        assertEquals("约定", log.at(base).single().content)
        log.append(a, listOf(Change("M1", "已赴约")))
        assertEquals("已赴约", log.at(a).single().content)
        log.append(base, listOf(Change(null, "周六")))
        assertEquals(listOf("已赴约", "周六"), log.at(a).map { it.content })
        assertEquals(listOf("约定", "周六"), log.at(b).map { it.content })
        log.append(a, listOf(Change("M1", null)))
        assertEquals("周六", log.at(a).single().content)
        assertEquals(2, log.at(base).size)
        assertTrue(log.at(listOf(base.first().copy(contentRevision = 1))).isEmpty())
    }

    @Test fun cancellingAnEnqueuedSaveDoesNotReuseItsSequence() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val nodes = listOf(ChatMessage(1, 0, false, "共同"))
        val release = CompletableDeferred<Unit>()
        try {
            checkNotNull(store.loaded.await())
            val log = MemoryLog(1, store.writer)
            val started = CompletableDeferred<Unit>()
            store.writer.enqueue { started.complete(Unit); release.await() }
            started.await()
            val save = launch(start = CoroutineStart.UNDISPATCHED) { log.append(nodes, listOf(Change(null, "第一条"))) }
            save.cancel()
            release.complete(Unit)
            save.join()
            assertTrue(log.append(nodes, listOf(Change(null, "第二条"))))
            val rows = store.writer.awaitResult { nativeData().operations() }!!
            assertEquals(listOf("M1", "M2"), rows.map { it.fact })
            assertEquals(log.at(nodes), MemoryLog(1, null, rows).at(nodes))
        } finally {
            release.complete(Unit)
            store.close().join()
        }
    }

    @Test fun memoryOnlyPersistsOperationsAndReusesTheReplayedFacts() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        val nodes = listOf(ChatMessage(1, 0, false, "共同"))
        try {
            checkNotNull(store.loaded.await())
            val log = MemoryLog(1, store.writer)
            log.append(nodes, listOf(Change(null, "约定")))
            assertEquals("约定", log.at(nodes).single().content)
            assertEquals(0L, store.writer.awaitResult { renders().bytes() })
        } finally {
            store.close().join()
        }
        val reopened = ChatStore(path)
        try {
            val rows = checkNotNull(reopened.loaded.await()).operations
            val log = MemoryLog(1, reopened.writer, rows)
            val facts = log.at(nodes)
            assertEquals("约定", facts.single().content)
            assertSame(facts, log.at(nodes))
            assertEquals(0L, reopened.writer.awaitResult { renders().bytes() })
        } finally {
            reopened.close().join()
        }
    }

    @Test fun sharedReplyCacheRestartBackupAndDisable() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                val host = state.plugins.native
                host.storage(LongTermMemory.id).put("judge:${chat.preset.id}", "false")
                val cache = state.plugins.cache("a", chat.id)!!
                cache.write("k", "1", "命中")
                assertEquals("命中", cache.read("k", "1"))
                assertNull(cache.read("k", "2"))
                assertNull(state.plugins.cache("b", chat.id)!!.read("k", "1"))
                chat.draft = "周六"
                val preview = chat.preview.parts
                assertEquals(PromptPurpose.Format, preview.last().purpose)
                chat.send(this)
                until { !chat.busy && host.log(chat).at(chat.messages).isNotEmpty() }
                assertEquals(preview, calls.single())
                assertEquals(choices, chat.messages.last().extension("plugin:${Galgame.id}"))
                assertEquals("晚安<UpdateVariable>_.add('x',1)</UpdateVariable>", chat.messages.last().text)
                assertTrue(chat.preview.parts.any { it.purpose == PromptPurpose.Recall && "周六看烟花" in it.text })
                assertTrue(chat.lastRequest!!.forCompression(chat.messages, null, chat.messages.size).none { "lw-plugin" in it.text })
                val other = state.chats[1]
                assertTrue(host.log(other).at(other.messages).isEmpty())
                host.select(other.id, LongTermMemory.id)
                host.select(0, "")
                assertNull(host.provider(chat))
                assertSame(LongTermMemory, host.provider(other))
                assertTrue(chat.preview.parts.none { it.purpose == PromptPurpose.Recall })
                host.select(chat.id, "off")
                host.select(0, LongTermMemory.id)
                assertNull(host.provider(chat))
                host.select(chat.id, "")
                assertTrue(state.exportData(state.backupOptions().filterKeys { it == BackupGroup.Chats || it == BackupGroup.Plugins }, out))
            }
            reopen(path, client) { state ->
                val chat = state.current
                assertEquals("周六看烟花", state.plugins.native.log(chat).at(chat.messages).single().content)
                assertEquals("命中", state.plugins.cache("a", chat.id)!!.read("k", "1"))
                assertTrue(state.renderStore!!.clear())
                assertNull(state.plugins.cache("a", chat.id)!!.read("k", "1"))
            }
            reopen(path, client) { state ->
                val chat = state.current
                assertEquals("周六看烟花", state.plugins.native.log(chat).at(chat.messages).single().content)
            }
            val backup = DataBackup { out.toByteArray().inputStream() }
            reopen("$path.new", client) { state ->
                assertTrue(state.importData(backup, backup.options))
                val chat = state.chats.single { it.title == "东岸来信" }
                assertEquals("周六看烟花", state.plugins.native.log(chat).at(chat.messages).single().content)
                assertSame(LongTermMemory, state.plugins.native.provider(chat))
            }
        }
        assertEquals(1, calls.size)
    }

    @Test fun archivesWithoutNativeTablesRestoreOriginalSlotsAndExtensions() = withDatabase { path ->
        val original = ByteArrayOutputStream()
        reopen(path) { state ->
            val chat = state.prepare()
            val shelf = state.plugins.enableBuiltIn("role-shelf")
            state.plugins.select(null, SelectedView(shelf, ViewSlot.Home))
            val message = chat.messages.last()
            assertTrue(chat.saveExtension(message.id, "plugin:${Galgame.id}", MessageExtension(message.contentRevision, choices)))
            assertTrue(state.exportData(state.backupOptions().filterKeys { it == BackupGroup.Chats || it == BackupGroup.Plugins }, original))
        }
        val legacy = ByteArrayOutputStream()
        ZipOutputStream(legacy).use { output ->
            ZipInputStream(original.toByteArray().inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (entry.name.substringAfter('/') in setOf("native_data", "memory_operation")) continue
                    output.putNextEntry(ZipEntry(entry.name))
                    input.copyTo(output)
                    output.closeEntry()
                }
            }
        }
        val backup = DataBackup { legacy.toByteArray().inputStream() }
        reopen("$path.old", client) { state ->
            assertTrue(state.importData(backup, backup.options))
            val chat = state.chats.single { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            assertSame(RoleShelf, state.plugins.selected()?.plugin?.native)
            assertSame(Galgame, state.plugins.selected(chat)?.plugin?.native)
            assertEquals(choices, chat.messages.last().extension("plugin:${Galgame.id}"))
            assertTrue(state.plugins.native.log(chat).at(chat.messages).isEmpty())
        }
    }

    @Test fun independentRequestsMergeAndDecisionRequiresTrue() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                val host = state.plugins.native
                val key = "mode:${chat.preset.id}"
                host.storage(LongTermMemory.id).put(key, "Independent")
                host.storage(Galgame.id).put(key, "Independent")
                answer = "普通回复"
                chat.draft = "出发"
                chat.send(this)
                until { calls.size == 2 && host.log(chat).at(chat.messages).isNotEmpty() }
                assertTrue(calls.first().none { "lw-reply" in it.text })
                assertContains(calls.last().last().text, "改期保留")
                assertContains(calls.last().last().text, Galgame.fields().single().instruction)
                assertTrue(calls.last().any { it.text == "普通回复" })
                assertEquals(choices, chat.messages.last().extension("plugin:${Galgame.id}"))
                host.storage(Galgame.id).put(key, "Off")
                host.storage(LongTermMemory.id).put(key, "Main")
                answer = body + """<lw-plugin id="luminaweave.memory">{"extract":false}</lw-plugin>"""
                chat.send(this)
                until { !chat.busy }
                assertEquals(3, calls.size)
                answer = answer.replace("false", "true")
                chat.regenerate(this, chat.messages.last())
                until { calls.size >= 5 }
                assertEquals(5, calls.size)
                for (parts in listOf(calls[2], calls[3])) assertEquals(1, parts.count { it.purpose == PromptPurpose.Format })
            }
        }
    }

    private suspend fun AppState.prepareExtraction(timing: Timing, limit: Int? = null): Conversation {
        val chat = prepare()
        val preset = chat.preset.id
        plugins.native.storage(Galgame.id).put("mode:$preset", "Off")
        val config = plugins.native.storage(LongTermMemory.id)
        config.put("timing:$preset", timing.name)
        config.put("interval:$preset", "2")
        if (limit != null) {
            val small = model.copy(id = "small", maxInput = limit)
            library.configs[small.id] = small
            config.put("model:$preset", small.id)
        }
        answer = "好的"
        return chat
    }

    @Test fun acceptedItemChangesReachTheInventoryAndSurviveRestart() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepareExtraction(Timing.Decide)
                val host = state.plugins.native
                suspend fun turn(input: String, body: String, operation: String) {
                    answer = """<lw-reply>$body</lw-reply><lw-plugin id="luminaweave.memory">{"extract":true}</lw-plugin>"""
                    memory = """<lw-plugin id="luminaweave.memory">{"operations":[$operation]}</lw-plugin>"""
                    val previous = host.log(chat).at(chat.messages)
                    chat.draft = input
                    chat.send(this)
                    until { !chat.busy && host.log(chat).at(chat.messages) != previous }
                }
                turn("接过银钥匙", "银钥匙落进你手里。",
                    """{"op":"add","table":"item","fields":{"name":"银钥匙","owner":"我","quantity":1}}""")
                val key = host.inventory(chat)!!.items.single()
                val at = chat.messages.size
                turn("把银钥匙还给阿遥", "阿遥收下了银钥匙。",
                    """{"op":"update","id":"${key.id}","fields":{"owner":"阿遥"}}""")
                assertTrue(host.inventory(chat)!!.items.isEmpty())
                assertEquals(key, host.inventory(chat, at = at)!!.items.single())
                assertEquals(4, calls.size)
            }
            reopen(path, client) { state ->
                val chat = state.current
                val host = state.plugins.native
                assertTrue(host.inventory(chat)!!.items.isEmpty())
                assertEquals("阿遥", host.log(chat).position(chat).table("item")!!.rows.single().fact.fields["owner"])
                assertEquals(4, calls.size)
            }
        }
    }

    @Test fun inventoryTradeOnlyTakesEffectOnTheBranchWithConfirmedItemChanges() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepareExtraction(Timing.Decide)
                val host = state.plugins.native
                val log = host.log(chat)
                assertTrue(log.append(chat.messages, listOf(
                    Change(null, null, table = "item", fields = mapOf("name" to "怀表", "owner" to "我"))
                )))
                val watch = host.inventory(chat)!!.items.single()
                val offer = "我把怀表递给守卫，问他能不能换一把钥匙"
                chat.fillDraft(offer)
                assertTrue(calls.isEmpty())
                answer = """<lw-reply>守卫摇摇头。</lw-reply><lw-plugin id="luminaweave.memory">{"extract":false}</lw-plugin>"""
                chat.send(this)
                until { !chat.busy }
                assertEquals(offer, calls.single().single { it.purpose == PromptPurpose.Turn }.text)
                assertEquals(watch, host.inventory(chat)!!.items.single())
                val refused = chat.active

                answer = """<lw-reply>守卫收下怀表，递给你钥匙。</lw-reply><lw-plugin id="luminaweave.memory">{"extract":true}</lw-plugin>"""
                memory = """<lw-plugin id="luminaweave.memory">{"operations":[
                    {"op":"update","id":"${watch.id}","fields":{"owner":"守卫"}},
                    {"op":"add","table":"item","fields":{"name":"钥匙","owner":"我"}}
                ]}</lw-plugin>"""
                extractionGate = CompletableDeferred()
                chat.regenerate(this, chat.messages.last())
                until { !chat.busy && extractions.isNotEmpty() }
                val accepted = chat.active
                assertEquals(watch, host.inventory(chat)!!.items.single())
                chat.select(refused)
                extractionGate!!.complete(Unit)
                extractions.single().join()
                assertEquals(watch, host.inventory(chat)!!.items.single())
                assertEquals("钥匙", host.inventory(chat, accepted)!!.items.single().name)
            }
            reopen(path, client) { state ->
                val chat = state.current
                val host = state.plugins.native
                assertEquals("怀表", host.inventory(chat)!!.items.single().name)
                chat.select(chat.branches.single { it.messages.last().text == "守卫收下怀表，递给你钥匙。" })
                assertEquals("钥匙", host.inventory(chat)!!.items.single().name)
                assertEquals(3, calls.size)
            }
        }
    }

    @Test fun mappedTradeFollowsTheReplyVariableUpdateAcrossBranchesAndRestart() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"守卫","first_mes":"钟楼前。<initvar>行囊: {怀表: 1, 钥匙: 0}</initvar>",
            "extensions":{"luminaweave_inventory":["行囊"]}}""".encodeToByteArray())
        suspend fun AppState.itemName(): String {
            tavern.refresh()
            assertNull(tavern.error)
            return plugins.native.inventory(current)!!.items.single().name
        }
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.plugins.enableTavern(false)
                assertTrue(state.saveCharacter(card, true))
                val chat = state.current
                chat.rename("钟楼")
                state.plugins.native.select(chat.id, "off")
                state.plugins.setOverride(state.plugins.enableBuiltIn("mvu"), chat, true)
                state.configureModel(model.item(""), service, model)
                assertEquals("怀表", state.itemName())
                chat.fillDraft("我拿出怀表，向守卫换钥匙")
                answer = "守卫同意了。"
                chat.send(this)
                until { !chat.busy }
                assertEquals("怀表", state.itemName())
                answer += "<UpdateVariable>_.add('行囊.怀表', -1);_.add('行囊.钥匙', 1);</UpdateVariable>"
                chat.regenerate(this, chat.messages.last())
                until { !chat.busy }
                assertEquals("钥匙", state.itemName())
            }
            reopen(path, client) { state ->
                assertEquals("钥匙", state.itemName())
                state.current.select(state.current.branches.first())
                assertEquals("怀表", state.itemName())
                assertEquals(2, calls.size)
            }
        }
    }

    @Test fun extractionAndPredictionOnlyReadThePromptSideOfRegex() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepareExtraction(Timing.Turn)
                state.library.globalScripts = listOf(io.github.kineks0_0.luminaweave.domain.regex.RegexScript(
                    find = "<状态>.*?</状态>", targets = listOf(1, 2), promptOnly = true))
                chat.draft = "出发<状态>仅展示</状态>"
                answer = "到了<状态>仅展示</状态>"
                chat.send(this)
                until { !chat.busy && extractions.isNotEmpty() }
                extractions.single().join()
                assertTrue(calls.flatten().none { "仅展示" in it.text })
                assertTrue(calls.last().any { it.text == "到了" })
                val session = state.plugins.native.session(LongTermMemory, chat, chat.active, chat.messages)
                assertEquals(answer, session.message(session.size - 1).text)
            }
        }
    }

    @Test fun memoryBudgetOnlyExposesIdsThatFitAlongsideOneMessage() {
        val path = listOf(ChatMessage(1, 0, false, "阿遥收下了银钥匙，抬头看了看还在下雨的天空。"))
        val key = Fact("M7", "我持有银钥匙", 1, 0)
        val other = Fact("M2", "上周在东码头看烟花", 2, 0)
        val field = LongTermMemory.fields().single()
        val request = FieldRequest(LongTermMemory, field, OutputMode.Independent, model, service, facts = listOf(key, other))
        fun size(task: ModelTask) = countInput(model, listOf(task).parts()).total
        fun batch(limit: Int) = request.copy(model = model.copy(maxInput = limit)).batch(path, 0)
        val full = size(request.task(path, 0..0))
        val normal = assertNotNull(batch(full))
        assertEquals(0..0, normal.range)
        assertEquals(request.facts, normal.request.facts)
        val trimmed = assertNotNull(batch(full - 1))
        assertEquals(field, trimmed.request.field)
        assertEquals(listOf(key), trimmed.request.facts)
        assertTrue(size(trimmed) <= full - 1)

        val one = size(request.copy(facts = listOf(key)).task(path, 0..0))
        val partial = assertNotNull(batch(one))
        assertEquals(listOf(key), partial.request.facts)
        assertEquals(one, size(partial))
        assertContains(listOf(partial).parts().first().text, "[M7]")
        assertFalse("M7" in listOf(partial).parts().last().text)
        assertTrue(listOf(partial).parts().none { "M2" in it.text })
        val bare = size(request.copy(facts = emptyList()).task(path, 0..0))
        assertTrue(assertNotNull(batch(bare)).request.facts.isEmpty())
        assertNull(batch(bare - 1))

        val turn = request.copy(model = model.copy(maxInput = one)).task(path, 0..0)
        val group = groupRequests(listOf(turn)) { countInput(model, it.parts()).total <= one }.single()
        assertEquals(listOf(key), group.single().request.facts)
        assertFalse(group.single().compatible(turn))
    }

    @Test fun trimmingRecallDoesNotSplitAnExistingBatchToMakeRoomForMoreFacts() {
        val path = listOf(ChatMessage(1, 0, true, "归还银钥匙"), ChatMessage(2, 1, false, "阿遥收好了"))
        val field = LongTermMemory.fields().single()
        val request = FieldRequest(LongTermMemory, field, OutputMode.Independent, model, service)
        val key = Fact("M7", "我持有银钥匙", 1, 0)
        val limit = countInput(model, listOf(request.copy(facts = listOf(key)).task(path, path.indices)).parts()).total
        val facts = listOf(Fact("M1", "旧事".repeat(limit), 1, 0), key)
        val batch = assertNotNull(request.copy(model = model.copy(maxInput = limit), facts = facts).batch(path, 0))
        assertEquals(path.indices, batch.range)
        assertEquals(listOf(key), batch.request.facts)
        assertTrue(countInput(model, listOf(batch).parts()).total <= limit)

        val bare = countInput(model, listOf(request.task(path, path.indices)).parts()).total
        val messagesOnly = assertNotNull(request.copy(model = model.copy(maxInput = bare), facts = facts).batch(path, 0))
        assertEquals(path.indices, messagesOnly.range)
        assertTrue(messagesOnly.request.facts.isEmpty())
        assertContains(listOf(messagesOnly).parts().last().text, "所有操作只能用 add")
    }

    @Test fun hiddenRowsDoNotUseTheMemoryBudgetOrShiftBatchProgress() {
        val request = FieldRequest(LongTermMemory, LongTermMemory.fields().single(), OutputMode.Independent, model, service)
        val hidden = ChatMessage(2, 1, false, "隐藏".repeat(9000), extensions = hiddenExtension(0))
        val path = listOf(ChatMessage(1, 0, true, "出发"), hidden, ChatMessage(3, 2, false, "到达"))
        val batch = assertNotNull(request.batch(path, 0))
        assertEquals(path.indices, batch.range)
        assertEquals(listOf("出发", "到达"), batch.context.map { it.text })
        assertNull(request.batch(listOf(hidden), 0))
    }

    @Test fun editingTheUserTurnInvalidatesPendingExtraction() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepareExtraction(Timing.Turn)
                extractionGate = CompletableDeferred()
                chat.draft = "周六看烟花"
                chat.send(this)
                until { !chat.busy && extractions.isNotEmpty() }
                assertTrue(chat.editMessage(chat.messages[chat.messages.lastIndex - 1], "周日去游泳"))
                extractionGate!!.complete(Unit)
                extractions.single().join()
                assertTrue(state.plugins.native.log(chat).at(chat.messages).isEmpty())
            }
        }
    }

    @Test fun queuedExtractionRecomputesHistoryAndFactsAfterCommit() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepareExtraction(Timing.Periodic)
                extractionGate = CompletableDeferred()
                chat.draft = "约定一"
                chat.send(this)
                until { !chat.busy && extractions.size == 1 }
                chat.draft = "约定二"
                chat.send(this)
                until { !chat.busy }
                extractionGate!!.complete(Unit)
                until { extractions.size == 2 }
                extractions.joinAll()
                assertEquals(listOf("约定二", "好的"), calls.last().filter { it.role != "system" }.map { it.text })
                assertTrue(calls.last().first().text.contains("[M1] 周六看烟花"))
            }
        }
    }

    @Test fun periodicSplitsAtBudgetAndSkipsOnlyAnOversizedMessage() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val first = "山".repeat(360)
                val second = "海".repeat(360)
                val limit = model.memoryBatchLimit(first, second, "周六看烟花")
                val chat = state.prepareExtraction(Timing.Periodic, limit)
                val host = state.plugins.native
                answer = second
                chat.draft = first
                chat.send(this)
                until { !chat.busy && extractions.size >= 2 }
                extractions.last().join()
                assertContains(calls.last().first().text, "[M1] 周六看烟花")
                assertEquals(listOf(first, answer), calls.drop(1).flatMap { parts -> parts.filter { it.role != "system" }.map { it.text } })
                assertEquals(chat.messages.takeLast(2).map { it.id }, host.log(chat).at(chat.messages).map { it.message })
                answer = "继续"
                chat.draft = "长".repeat(1000)
                chat.send(this)
                until { !chat.busy && extractions.size >= 3 }
                extractions.last().join()
                assertTrue(chat.notice.orEmpty().contains("超出"))
                assertEquals(listOf("继续"), calls.last().filter { it.role != "system" }.map { it.text })
                chat.draft = "新消息"
                chat.send(this)
                until { !chat.busy && extractions.size >= 4 }
                extractions.last().join()
                assertEquals(listOf("新消息", "继续"), calls.last().filter { it.role != "system" }.map { it.text })
                val batches = calls.filter { it.last().text.startsWith("仅分析") }
                assertEquals(4, batches.size)
                assertTrue(batches.all { countInput(model, it).total <= limit })
            }
        }
    }

    @Test fun periodicCountsNewMessagesAndSummarySharesOneCall() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                val host = state.plugins.native
                val preset = chat.preset.id
                host.storage(Galgame.id).put("mode:$preset", "Off")
                val config = host.storage(LongTermMemory.id)
                config.put("timing:$preset", "Periodic")
                config.put("interval:$preset", "4")
                answer = "一轮"
                repeat(2) {
                    chat.draft = "约定 $it"
                    chat.send(this)
                    until { !chat.busy }
                    if (it == 0) assertEquals(1, calls.size)
                }
                until { host.log(chat).at(chat.messages).size == 1 }
                assertEquals(3, calls.size)
                assertEquals(4, calls.last().dropLast(1).size)
                config.put("timing:$preset", "Summary")
                assertTrue(chat.preview.parts.none { it.purpose == PromptPurpose.Format })
                answer = "<lw-reply>累计摘要</lw-reply>" + memory
                chat.compress(this, 0)
                chat.active.backgroundCheck?.join()
                chat.active.compression?.result?.await()
                until { host.log(chat).at(chat.messages).size == 2 }
                assertEquals("累计摘要", chat.summary?.text)
                assertEquals(4, calls.size)
                assertTrue(calls.last().none { it.purpose == PromptPurpose.Recall || it.purpose == PromptPurpose.Format })
            }
        }
    }

    @Test fun disablingMidStreamDropsDataAndDependenciesRemainManual() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                val plugins = state.plugins
                assertTrue(plugins.tavernEnabled)
                assertTrue(plugins.mvuEnabled(chat))
                plugins.enableTavern(false)
                assertFalse(plugins.mvuEnabled(chat))
                plugins.setOverride(plugins.enableBuiltIn("mvu"), chat, true)
                plugins.enableTavern(true)
                plugins.enableTavern(false)
                assertTrue(plugins.mvuEnabled(chat))
                gate = CompletableDeferred()
                chat.draft = "继续"
                chat.send(this)
                until { calls.isNotEmpty() }
                plugins.select(chat, null)
                plugins.native.select(chat.id, "off")
                gate!!.complete(Unit)
                until { !chat.busy }
                assertNull(chat.messages.last().extension("plugin:${Galgame.id}"))
                assertTrue(plugins.native.log(chat).at(chat.messages).isEmpty())
            }
        }
    }

    @Test fun cancelledStreamKeepsOnlyBody() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                val chat = state.prepare()
                gate = CompletableDeferred()
                chat.draft = "你好"
                chat.send(this)
                until { calls.isNotEmpty() }
                chat.stop()
                assertEquals("晚安<UpdateVariable>_.add('x',1)</UpdateVariable>", chat.messages.last().text)
                assertNull(chat.messages.last().extension("plugin:${Galgame.id}"))
                assertTrue(state.plugins.native.log(chat).at(chat.messages).isEmpty())
            }
        }
    }
}
