package io.github.kineks0_0.luminaweave.app.storage

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.conversation.deleteSelection
import io.github.kineks0_0.luminaweave.data.local.conversation.history
import io.github.kineks0_0.luminaweave.data.local.library.saveCharacter
import io.github.kineks0_0.luminaweave.data.local.plugin.setChatPlugin
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.sdk.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class ChatStoreTest {
    @Test
    fun failedSendKeepsTheDraftAndNeverRequestsAnOrphanReply() = withDatabase { path ->
        var calls = 0
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                calls++
                onSent()
                onText("收到")
                return null
            }
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_input BEFORE INSERT ON message
                WHEN NEW.fromUser=1 AND NEW.body='后续输入' BEGIN SELECT RAISE(ABORT, 'reject input'); END""")
        }
        reopen(path, client) { state ->
            val chat = state.sessions.single { it.title == "东岸来信" }
            state.open(chat)
            val model = ChatModel("main", "local", "chat", 8192, 512)
            state.configureModel(model.item(""), ChatService("local", "本机", "http://localhost", ""), model)
            val before = chat.messages.toList()
            chat.fillDraft(" 后续输入 ", "表单")
            coroutineScope { chat.send(this) }
            assertEquals(0, calls)
            assertEquals(before, chat.messages)
            assertFalse(chat.busy)
            assertFalse(chat.active.awaitingFirstChunk)
            assertEquals(" 后续输入 ", chat.draft)
            assertEquals("表单", chat.active.draftData)
            assertEquals("保存失败，请重试", chat.notice)
        }
        reopen(path, client) { state ->
            val chat = state.current
            assertEquals("寄信的人，是你自己。", chat.messages.last().text)
            assertEquals(" 后续输入 ", chat.draft)
            assertEquals("表单", chat.active.draftData)
            chat.draft = "重试"
            coroutineScope { chat.send(this) }
            assertEquals(1, calls)
        }
        reopen(path) { state ->
            val (input, reply) = state.current.messages.takeLast(2)
            assertEquals("重试", input.text)
            assertEquals(input.id, reply.parentId)
            assertEquals("收到", reply.text)
        }
    }

    @Test
    fun stoppingAndSendingAgainDuringAFailedWriteRestoresInputsInOrder() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_input BEFORE INSERT ON message
                WHEN NEW.body='未发送' BEGIN SELECT RAISE(ABORT, 'reject input'); END""")
        }
        val store = ChatStore(path)
        val state = AppState(false, store)
        val release = CompletableDeferred<Unit>()
        try {
            state.restore()
            val chat = state.sessions.single { it.title == "东岸来信" }
            state.open(chat)
            val tip = chat.messages.last()
            chat.draft = "未发送"
            store.writer.enqueue { release.await() }
            coroutineScope {
                chat.send(this)
                chat.stop()
                chat.draft = "下一条"
                chat.send(this)
                chat.stop()
                chat.draft = "草稿"
                release.complete(Unit)
            }
            assertFalse(chat.busy)
            assertEquals(tip, chat.messages.last())
            assertEquals("未发送\n下一条\n草稿", chat.draft)
        } finally {
            release.complete(Unit)
            store.closeAfter(state)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals("寄信的人，是你自己。", chat.messages.last().text)
            assertFalse(chat.active.awaitingFirstChunk)
            assertEquals("未发送\n下一条\n草稿", chat.draft)
        }
    }

    @Test
    fun failedReplyCannotBecomeTheParentOfTheNextInput() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_reply BEFORE INSERT ON message
                WHEN NEW.fromUser=0 BEGIN SELECT RAISE(ABORT, 'reject reply'); END""")
        }
        reopen(path) { state ->
            val chat = state.sessions.single { it.title == "东岸来信" }
            state.open(chat)
            chat.draft = "第一条"
            coroutineScope { chat.send(this) }
            chat.draft = "下一条"
            coroutineScope { chat.send(this) }
            assertEquals("下一条", chat.draft)
            assertFalse(chat.busy)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals("第一条", chat.messages.last().text)
            assertTrue(chat.active.awaitingFirstChunk)
            assertEquals("下一条", chat.draft)
        }
    }

    @Test
    fun failedRetryKeepsTheSavedInputAndTheNextDraftSeparate() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            val job = Job()
            chat.draft = "已保存"
            chat.send(CoroutineScope(coroutineContext + job))
            chat.draft = "下一条"
            job.cancelAndJoin()
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_retry BEFORE INSERT ON branch
                WHEN NEW.waiting=1 BEGIN SELECT RAISE(ABORT, 'reject retry'); END""")
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(chat.active.awaitingFirstChunk)
            coroutineScope { chat.retry(this) }
            assertTrue(state.operationFailed)
            assertFalse(chat.busy)
            assertTrue(chat.active.awaitingFirstChunk)
            assertEquals("已保存", chat.messages.single().text)
            assertEquals("下一条", chat.draft)
        }
    }

    @Test
    fun failedForkRestoresTheReadingPositionDraftAndPendingPersona() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_fork BEFORE INSERT ON branch
                WHEN NEW.id=3 BEGIN SELECT RAISE(ABORT, 'reject fork'); END""")
        }
        reopen(path) { state ->
            val chat = state.sessions.single { it.title == "东岸来信" }
            state.open(chat)
            val original = chat.active
            val node = chat.messages.first().id
            chat.select(original, node)
            state.selectPersona(state.library.items.first { it.id == "boat" })
            val personas = state.library.personas.toMap()
            chat.fillDraft("在钟楼等我", "地点")
            coroutineScope { chat.send(this) }
            assertEquals(2, chat.branches.size)
            assertEquals(original, chat.active)
            assertEquals(node, chat.historyPosition)
            assertEquals(personas, state.library.personas.toMap())
            assertEquals("在钟楼等我", chat.draft)
            assertEquals("地点", chat.active.draftData)
            assertFalse(chat.busy)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(2, chat.branches.size)
            assertEquals(chat.messages.single().id, chat.historyPosition)
            assertEquals("boat", state.library.persona(chat))
            assertEquals("在钟楼等我", chat.draft)
            assertEquals("地点", chat.active.draftData)
        }
    }

    @Test
    fun copyInMemoryKeepsDraftAndBranchChangesLocal() = runBlocking {
        val state = sampleState()
        val source = state.chats.single { it.title == "东岸来信" }
        source.draft = "原草稿"
        state.copyChat(source).join()
        val copy = state.current
        assertEquals("原草稿", copy.draft)
        copy.draft = "新草稿"
        copy.select(copy.branches.last())
        assertEquals("原草稿", source.draft)
        assertEquals(1, source.active.id)
        assertEquals(2, copy.active.id)
    }

    @Test
    fun copyKeepsOriginalSettingsAndRespectsLaterNavigation() = withDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        val release = CompletableDeferred<Unit>()
        try {
            state.restore()
            val source = state.sessions.single { it.title == "东岸来信" }
            state.open(source)
            val settings = state.plugins.native.storage("test", source.id)
            settings.put("name", "东岸")
            store.writer.enqueue { release.await() }
            val write = launch(start = CoroutineStart.UNDISPATCHED) {
                state.plugins.native.log(source).append(source.messages, listOf(Change(null, "信使来访")))
            }
            val job = state.copyChat(source)
            settings.put("name", "西岸")
            state.start(Role.Lan)
            val selected = state.current
            release.complete(Unit)
            write.join()
            job.join()
            assertEquals(selected, state.current)
            val copy = state.sessions.single { it.title == "东岸来信 副本" }
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals("信使来访", state.plugins.native.log(copy).at(copy.messages).single().content)
        } finally {
            release.complete(Unit)
            store.closeAfter(state)
        }
        reopen(path) { restored ->
            val copy = restored.sessions.single { it.title == "东岸来信 副本" }
            assertEquals("东岸", restored.plugins.native.storage("test", copy.id).get("name"))
            restored.open(copy)
            assertEquals("信使来访", restored.plugins.native.log(copy).at(copy.messages).single().content)
        }
    }

    @Test
    fun failedCopyLeavesNoSessionOrBindings() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_copy BEFORE INSERT ON message
                BEGIN SELECT RAISE(ABORT, 'reject copy'); END""")
        }
        reopen(path) { state ->
            val before = state.chats.toList()
            val presets = state.library.presetIds.toMap()
            state.copyChat(state.sessions.single { it.title == "东岸来信" }).join()
            assertTrue(state.operationFailed)
            val trace = checkNotNull(state.storageErrorTrace)
            assertTrue("SQLiteException" in trace)
            assertFalse("reject copy" in trace)
            state.dismissStorageError()
            assertNull(state.storageErrorTrace)
            assertEquals(before, state.chats.toList())
            assertEquals(presets, state.library.presetIds.toMap())
            assertFalse(state.saving)
        }
        reopen(path) { state -> assertFalse(state.sessions.any { it.title.endsWith("副本") }) }
    }

    @Test
    fun copyUnopenedChatPreservesBranchesAndKeepsEditsIndependent() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.single { it.title == "东岸来信" }
            state.open(chat)
            chat.select(chat.branches.last(), chat.messages.first().id)
            chat.draft = "待发送"
            state.plugins.native.storage("test", chat.id).put("name", "东岸")
            state.art.update(Illustration(chat.id, 1, 0, "信封"), byteArrayOf(1))
            state.open(state.chats.last())
        }
        reopen(path) { state ->
            val source = state.chats.single { it.title == "东岸来信" }
            assertFalse(source.historyLoaded)
            state.copyChat(source).join()
            val copy = state.current
            assertEquals("东岸来信 副本", copy.title)
            assertEquals(2, copy.branches.size)
            assertEquals(source.active.id, copy.active.id)
            assertEquals(source.historyPosition, copy.historyPosition)
            assertTrue(copy.active.messages.last().text.contains("西岸"))
            assertEquals("待发送", copy.draft)
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals(copy.id, state.art.list(copy.id, 1).single().chat)
            copy.draft = "新草稿"
            assertTrue(copy.editMessage(copy.messages.single(), "新的问题"))
        }
        reopen(path) { state ->
            val copy = state.current
            assertEquals("新草稿", copy.draft)
            assertEquals("新的问题", copy.messages.single().text)
            assertEquals("东岸", state.plugins.native.storage("test", copy.id).get("name"))
            assertEquals("信封", state.art.list(copy.id, 1).single().prompt)
            val source = state.chats.single { it.title == "东岸来信" }
            state.open(source)
            assertEquals("待发送", source.draft)
            assertEquals("那寄信的人是谁？", source.messages.single().text)
        }
    }

    @Test
    fun upgradeKeepsOldMessagesAndStoresNewTimestamps() = withDatabase { path ->
        reopen(path) { it.start(Role.Lan); it.current.draft = "未发送" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE chat DROP COLUMN status")
            db.execSQL("ALTER TABLE model_config DROP COLUMN tokenizer")
            db.execSQL("ALTER TABLE message DROP COLUMN sentAt")
            db.execSQL("PRAGMA user_version = 16")
        }
        reopen(path) { state ->
            assertEquals(Role.Lan.opening, state.current.messages.single().text)
            assertNull(state.current.messages.single().sentAt)
            state.configureModel()
            state.start(Role.Lan)
            val chat = state.current
            chat.draft = "你好"
            coroutineScope { chat.send(this) }
        }
        reopen(path) { state ->
            val messages = state.current.messages
            assertEquals(3, messages.size)
            assertTrue(messages.all { it.sentAt != null })
        }
    }

    @Test
    fun failedChatDeletionRollsBackMessagesAndPluginSettings() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_delete BEFORE DELETE ON chat
                BEGIN SELECT RAISE(ABORT, 'reject deletion'); END""")
        }
        val store = ChatStore(path)
        try {
            val chat = checkNotNull(store.loaded.await()).chats.single { it.title == "东岸来信" }
            assertTrue(store.setChatPlugin(chat.id, "timeline", true))
            assertFalse(store.deleteSelection(listOf(chat.id), emptyList(), null, false))
        } finally {
            store.close().join()
        }
        val reopened = ChatStore(path)
        try {
            val saved = checkNotNull(reopened.loaded.await())
            val chat = saved.chats.single { it.title == "东岸来信" }
            val paths = checkNotNull(reopened.history(chat.id, chat.role)).paths
            assertEquals(2, paths.size)
            assertEquals("寄信的人，是你自己。", paths.first().messages.last().text)
            assertEquals(true, saved.pluginOverrides["timeline" to chat.id])
        } finally {
            reopened.close().join()
        }
    }

    @Test
    fun restoreLoadsOnlyCurrentHistoryAndPreviewsTheSelectedNode() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(listOf(state.current), state.chats.filter { it.historyLoaded })
            val chat = state.chats.first { it.title == "东岸来信" }
            assertEquals("寄信的人，是你自己。", chat.sessionPreview)
            assertTrue(chat.branches.all { it.messages.isEmpty() })
            state.open(chat)
            assertEquals(2, chat.messages.size)
            chat.select(chat.branches.last(), chat.messages.first().id)
            state.open(state.chats.last())
        }
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            assertFalse(chat.historyLoaded)
            assertEquals("那寄信的人是谁？", chat.sessionPreview)
            assertTrue(state.deleteChat(state.current))
            assertEquals(chat, state.current)
            assertTrue(chat.historyLoaded)
            assertEquals("那寄信的人是谁？", chat.messages.single().text)
            assertTrue(chat.active.messages.last().text.contains("西岸"))
        }
    }

    @Test
    fun removedPluginColumnDoesNotBlockChatRestore() = withEmptyDatabase { path ->
        reopen(path) { it.current.draft = "保留草稿" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("PRAGMA user_version = 14")
            db.execSQL("ALTER TABLE plugin_setting ADD COLUMN grants TEXT")
            db.execSQL("INSERT INTO plugin_setting(plugin, defaultEnabled) VALUES('sample', 1)")
        }
        reopen(path) { assertEquals("保留草稿", it.current.draft) }
        BundledSQLiteDriver().open(path).use { db ->
            db.prepare("SELECT defaultEnabled FROM plugin_setting WHERE plugin='sample'").use {
                assertTrue(it.step())
                assertTrue(it.getBoolean(0))
            }
        }
    }

    @Test
    fun closingDrainsDraftUpdatesInOrder() = withEmptyDatabase { path ->
        reopen(path) { state ->
            repeat(20) { state.current.draft = "草稿 $it" }
        }
        reopen(path) { state -> assertEquals("草稿 19", state.current.draft) }
    }

    @Test
    fun failedBookLinkRollsBackTheCharacterEdit() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        try {
            assertTrue(store.saveCharacter(CharacterDraft(Role.Lan)))
            val edited = Role.Lan.copy(title = "修改后的名字")
            assertFalse(store.saveCharacter(CharacterDraft(edited, linkedBooks = listOf("port", "port"))))
            assertFalse(store.failed)
            assertTrue(store.saveCharacter(CharacterDraft(Role.Nan)))
        } finally {
            store.close().join()
        }
        reopen(path) { state ->
            assertEquals(Role.Lan.title, state.library.role(Role.Lan.id).title)
            assertEquals(Role.Nan.title, state.library.role(Role.Nan.id).title)
            assertTrue(state.library.books.isEmpty())
        }
    }
}
