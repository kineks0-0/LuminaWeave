package io.github.kineks0_0.luminaweave.app.storage

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.art.*
import io.github.kineks0_0.luminaweave.data.local.backup.*
import io.github.kineks0_0.luminaweave.data.local.conversation.history
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.library.*
import io.github.kineks0_0.luminaweave.data.local.plugin.NativeRow
import io.github.kineks0_0.luminaweave.data.local.preset.assignPreset
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.chat.TurnData
import io.github.kineks0_0.luminaweave.domain.chat.blockPrefix
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryDrafts
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernMessageOwner
import io.github.kineks0_0.luminaweave.domain.prompt.PresetModule
import io.github.kineks0_0.luminaweave.domain.prompt.PromptDraft
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.RequestScope
import io.github.kineks0_0.luminaweave.domain.prompt.RequestSnapshot
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.domain.worldbook.EntryDraft
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.*

class DataBackupTest {
    private suspend fun AppState.archive(vararg groups: BackupGroup): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(exportData(backupOptions().filterKeys { it in groups }, out))
        return out.toByteArray()
    }

    @Test
    fun restorePreservesDraftAndHiddenChatsAcrossRestart() = withDatabase { path ->
        reopen(path) { it.current.draft = "待发送" }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("UPDATE chat SET status='Hidden' WHERE role='Yuan'")
        }
        lateinit var bytes: ByteArray
        reopen(path) { bytes = it.archive(BackupGroup.Chats) }
        val backup = DataBackup { bytes.inputStream() }
        val target = "$path.new"
        reopen(target) { state ->
            assertTrue(state.importData(backup, backup.options))
        }
        reopen(target) { state ->
            val draft = state.chats.single { it.status == ChatStatus.Draft }
            assertEquals("待发送", draft.draft)
            assertTrue(state.chats.any { it.role.id == "Yuan" && it.status == ChatStatus.Hidden })
            assertTrue(state.sessions.none { it.role.id == "Yuan" || it.draft == "待发送" })
            assertTrue(state.importData(backup, backup.options))
            assertEquals(1, state.chats.count { it.status == ChatStatus.Draft })
            assertEquals(2, state.chats.count { it.draft == "待发送" })
        }
    }

    @Test
    fun selectedChatsIncludeMissingRolesAndKeepLocalData() = withDatabase { path ->
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            bytes = state.archive(BackupGroup.Chats)
        }
        val backup = DataBackup { bytes.inputStream() }
        assertEquals(setOf(BackupGroup.Chats), backup.groups)
        val target = "$path.new"
        reopen(target) { state ->
            val local = state.current.id
            assertTrue(state.importData(backup, backup.options))
            assertEquals(Appearance.System, state.appearance)
            assertTrue(state.chats.any { it.id == local })
            assertEquals(1, state.chats.count { it.title == "东岸来信" })
            assertTrue(state.library.profiles.isEmpty())
        }
        reopen(target) { state ->
            val chat = state.chats.single { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            assertEquals("阿岚", chat.role.title)
            assertEquals(2, chat.branches.size)
            assertEquals("寄信的人，是你自己。", chat.messages.last().text)
        }
    }

    @Test
    fun singleChatOmitsRequestSnapshotsAndIgnoresThemInOlderArchives() = withDatabase { path ->
        val snapshot = RequestSnapshot(1, 1, listOf(
            PromptPart("system", "未勾选的世界书正文", "世界书"),
            PromptPart("system", "本机身份与预设", "预设")
        ), RequestScope(1, "custom", "https://local.example.test/v1/chat/completions", "model"))
        val single = ByteArrayOutputStream()
        val backup = ByteArrayOutputStream()
        val source = ChatStore(path)
        try {
            val chat = assertNotNull(source.loaded.await()).chats.single { it.title == "东岸来信" }
            source.request(chat.id, snapshot)
            val selection = mapOf(
                BackupGroup.Chats to mapOf(chat.id.toString() to chat.title),
                BackupGroup.Characters to mapOf(chat.role.id to chat.role.title)
            )
            assertTrue(source.exportBackup(selection, single, includeKeys = false, singleChat = true))
            assertTrue(source.exportBackup(selection, backup, includeKeys = false))
        } finally { source.close().join() }

        val sections = mutableSetOf("Chats/request_scope", "Chats/request_part")
        ZipInputStream(single.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (sections.remove(entry.name)) assertEquals(0, zip.readBytes().size)
            }
        }
        assertTrue(sections.isEmpty())

        // 旧版单会话包和普通备份一样，带有完整的上次请求。
        val archive = DataBackup { backup.toByteArray().inputStream() }
        val target = ChatStore("$path.copy")
        try {
            for (singleChat in listOf(true, false)) {
                val saved = assertNotNull(archive.restore(target, archive.options, singleChat)).second
                val chat = saved.chats.maxBy { it.id }
                val history = assertNotNull(target.history(chat.id, chat.role))
                assertEquals(if (singleChat) null else snapshot, history.lastRequest)
                if (singleChat) assertNull(target.writer.awaitResult { conversations().requestScope(chat.id) })
            }
        } finally { target.close().join() }
    }

    @Test
    fun singleChatKeepsBranchDataAndOnlyOverwritesSelectedItems() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        val source = ChatStore(path)
        val book = WorldBook("book", "灯塔", listOf(WorldEntry(text = "白礁")))
        val preset = PromptPreset("custom", "剧情")
        val summary = MemorySummary(1, 2, 1, null, "信使来访", stale = true)
        val hidden = """{"is_hidden":true}"""
        try {
            val chat = assertNotNull(source.loaded.await()).chats.single { it.title == "东岸来信" }
            source.draft(chat.id, 2, "待发送", "表单")
            assertTrue(source.saveExtension(chat.id, 1, TavernMessageOwner, MessageExtension(0, hidden)))
            assertTrue(source.saveExtension(chat.id, 1, TurnData, MessageExtension(0, """{"选项":1}""")))
            assertTrue(source.saveExtension(chat.id, 1, blockPrefix(2) + "form", MessageExtension(0, """{"展开":true}""")))
            assertTrue(source.writer.commit { nativeData().put(NativeRow(chat.id, "test", "字段", "记录")) })
            assertTrue(source.saveSummary(chat.id, 1, summary))
            assertTrue(source.saveBook(book, setOf("Lan", "Nan"), emptySet(), true))
            source.assignChatBooks(chat.id, ChatBooks(linked = listOf(book.id), disabled = setOf(book.id)))
            assertTrue(source.savePersona(Persona("visitor", "来客"), true, listOf(book.id)))
            source.assignPersona(PersonaUse(chat.id), "visitor")
            val edit = PromptDraft(PresetModule.Chat, "draft", "未完成的预设", "", null)
            assertTrue(source.savePreset(preset, preset.defaults.copy(drafts = listOf(edit))).await())
            source.assignPreset(0, preset)
            source.assignPreset(chat.id, preset)
            source.saveArt(ArtRecord("role:Lan:reference", "role", "Lan", "image"), byteArrayOf(1))
            val selection = mapOf(
                BackupGroup.Chats to mapOf(chat.id.toString() to chat.title),
                BackupGroup.Characters to mapOf("Lan" to chat.role.title),
                BackupGroup.Personas to mapOf("visitor" to "来客"),
                BackupGroup.Books to mapOf(book.id to book.title),
                BackupGroup.Presets to mapOf(preset.id to preset.title)
            )
            assertTrue(source.exportBackup(selection, out, includeKeys = false, singleChat = true))
        } finally { source.close().join() }
        ZipInputStream(out.toByteArray().inputStream()).use { input ->
            while (input.nextEntry != null) assertFalse("未完成的预设" in input.readBytes().decodeToString())
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        val target = ChatStore("$path.copy")
        try {
            val chatOnly = backup.options.filterKeys { it == BackupGroup.Chats }
            assertNotNull(backup.restore(target, chatOnly, singleChat = true))
            assertEquals(setOf(Kind.Persona, Kind.Book), backup.missingLinks)
            assertTrue(backup.missingPreset)
            assertTrue(target.saveCharacter(CharacterDraft(Role.Lan.copy(title = "本地")), LibraryDrafts("未保存")))
            target.saveArt(ArtRecord("role:Lan:reference", "role", "Lan", "local"), byteArrayOf(2))
            val draft = EntryDraft(keyword = "草稿")
            assertTrue(target.saveBook(WorldBook(book.id, "旧书"), emptySet(), emptySet(), false,
                LibraryDrafts(entries = mapOf(0 to draft))))
            val keep = backup.options - BackupGroup.Characters - BackupGroup.Books
            val saved = assertNotNull(backup.restore(target, keep, singleChat = true)).second
            assertTrue(backup.missingLinks.isEmpty())
            assertFalse(backup.missingPreset)
            val chat = saved.chats.maxBy { it.id }
            assertEquals("本地", chat.role.title)
            assertEquals("local", target.loadArt().single().image)
            assertEquals("旧书", saved.library.worldBooks.getValue(book.id).title)
            assertEquals(ChatBooks(listOf(book.id), setOf(book.id)), saved.library.chatBooks[chat.id])
            assertEquals("visitor", saved.library.personas[PersonaUse(chat.id)])
            assertNull(saved.library.defaultPersona)
            assertEquals(preset.id, saved.library.preset(chat.id).id)
            assertEquals(PromptPreset.Standard.id, saved.library.preset(0).id)
            val branches = assertNotNull(target.history(chat.id, chat.role)).paths
            assertEquals(summary, branches.first().summaries.single())
            assertEquals(hidden, branches.first().messages.first().extension(TavernMessageOwner))
            assertEquals("待发送", branches.last().draft)
            assertEquals("表单", branches.last().draftData)
            assertEquals("""{"选项":1}""", branches.last().messages.first().extension(TurnData))
            assertEquals("""{"展开":true}""", branches.last().messages.first().extension(blockPrefix(2) + "form"))
            assertTrue(NativeRow(chat.id, "test", "字段", "记录") in saved.nativeSettings)
            val library = assertNotNull(backup.restore(target, backup.options, singleChat = true)).second.library
            assertEquals("阿岚", library.role("Lan").title)
            assertContentEquals(byteArrayOf(1), target.readArtImage(target.loadArt().single().image))
            assertEquals("未保存", library.drafts("Lan").name)
            assertTrue(library.pinned.isEmpty())
            assertEquals("白礁", library.worldBooks.getValue(book.id).entries.single().text)
            assertEquals(draft, library.drafts(book.id).entries[1])
            assertTrue(library.globalBooks.isEmpty())
            assertTrue(library.owners(book.id).isEmpty())
            assertTrue(library.personaBooks.isEmpty())
        } finally { target.close().join() }
    }

    @Test
    fun singleChatAddsUnlinkedBooksWithoutChangingLocalAssociations() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        reopen(path) { state ->
            val chat = state.chats.single { it.title == "东岸来信" }
            assertTrue(state.saveBook(WorldBook("shared", "雾港"), global = true))
            assertTrue(state.saveBook(WorldBook("extra", "岸边")))
            state.openTransfer(chat = chat)
            val request = assertNotNull(state.pendingBackup)
            val books = request.options.getValue(BackupGroup.Books).filterKeys { it in setOf("shared", "extra") }
            assertTrue(state.exportData(request.fixed + (BackupGroup.Books to books), out, singleChat = true))
        }
        val bytes = out.toByteArray()
        reopen("$path.new") { state ->
            assertTrue(state.saveBook(WorldBook("shared", "旧港")))
            assertTrue(state.saveBook(WorldBook("other", "岸边")))
            val backup = DataBackup { bytes.inputStream() }
            state.openTransfer(backup, singleChat = true)
            val request = assertNotNull(state.pendingBackup)
            assertEquals(setOf("extra"), request.initial.getValue(BackupGroup.Books).keys)
            val selected = request.fixed + (BackupGroup.Books to request.options.getValue(BackupGroup.Books))
            val before = state.chats.size
            val damaged = DataBackup { bytes.inputStream(0, bytes.size / 2) }
            assertFalse(state.importData(damaged, selected, singleChat = true))
            assertEquals(before, state.chats.size)
            assertEquals("旧港", state.library.worldBooks.getValue("shared").title)
            assertTrue(state.importData(backup, selected, singleChat = true))
            val chat = state.chats.single { it.title == "东岸来信" }
            assertEquals("雾港", state.library.worldBooks.getValue("shared").title)
            assertEquals(2, state.library.worldBooks.values.count { it.title == "岸边" })
            assertTrue(state.library.globalBooks.isEmpty())
            assertTrue(state.library.chatBooks[chat.id]?.linked.isNullOrEmpty())
        }
    }

    @Test
    fun singleChatCanRestoreUnmodifiedBuiltInsOverLocalEdits() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val chat = assertNotNull(store.loaded.await()).chats.single { it.title == "周末计划" }
            val preset = PromptPreset.Standard
            val selection = mapOf(
                BackupGroup.Chats to mapOf(chat.id.toString() to chat.title),
                BackupGroup.Characters to mapOf(chat.role.id to chat.role.title),
                BackupGroup.Presets to mapOf(preset.id to preset.title)
            )
            val out = ByteArrayOutputStream()
            assertTrue(store.writer.commit { conversations().setStatus(chat.id, "Draft") })
            assertTrue(store.exportBackup(selection, out, includeKeys = false, singleChat = true))
            assertTrue(store.saveCharacter(CharacterDraft(Role.Assistant.copy(bio = "改过的描述"))))
            val draft = PromptDraft(PresetModule.Chat, "pending", "本地草稿", "", null)
            assertTrue(store.savePreset(preset, preset.defaults.copy(historyLimit = 7, drafts = listOf(draft))).await())
            val backup = DataBackup { out.toByteArray().inputStream() }
            val saved = assertNotNull(backup.restore(store, selection, singleChat = true)).second
            assertEquals(ChatStatus.Saved, saved.chats.maxBy { it.id }.status)
            assertEquals(ChatStatus.Draft, saved.chats.single { it.id == chat.id }.status)
            val library = saved.library
            assertEquals(Role.Assistant.bio, library.role(chat.role.id).bio)
            assertEquals(preset.defaults.historyLimit, library.settingsFor(preset).historyLimit)
            assertEquals(listOf(draft), library.settingsFor(preset).drafts)
        } finally { store.close().join() }
    }

    @Test
    fun olderArchiveKeepsSummariesWithoutStaleFlag() = withDatabase { path ->
        val legacy = ByteArrayOutputStream()
        reopen(path) { state ->
            val id = state.chats.single { it.title == "东岸来信" }.id
            ZipInputStream(state.archive(BackupGroup.Chats).inputStream()).use { input ->
                ZipOutputStream(legacy).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "Chats/chat_summary") {
                            val row = """{"chat":"$id","branch":"1","version":"1","atCount":"2","covered":"1","baseVersion":null,"body":"旧摘要"}"""
                            output.write(row.encodeToByteArray())
                        } else input.copyTo(output)
                    }
                }
            }
        }
        reopen("$path.legacy") { state ->
            val backup = DataBackup { legacy.toByteArray().inputStream() }
            assertTrue(state.importData(backup, backup.options))
            val chat = state.chats.single { it.title == "东岸来信" }
            assertTrue(state.loadHistory(chat))
            assertEquals("旧摘要", chat.summary?.text)
        }
    }

    @Test
    fun emptyServiceCanBeBackedUpWithoutCredentials() = withDatabase { path ->
        lateinit var bytes: ByteArray
        val rule = BalanceRule(true, unit = "点", multiplier = "0.01")
        reopen(path) { state ->
            state.updateService(ChatService("empty", "Example", "https://example.com/v1", "private-key", balanceRule = rule))
            bytes = state.archive(BackupGroup.Models)
        }
        val backup = DataBackup { bytes.inputStream() }
        reopen("$path.new") { state ->
            assertTrue(state.importData(backup, backup.options))
            val saved = state.library.services.getValue("empty")
            assertEquals("Example", saved.name)
            assertEquals(rule, saved.balanceRule)
            assertTrue(saved.needsKey)
            assertNull(saved.balance)
            assertTrue(state.library.configs.isEmpty())
        }
    }

    @Test
    fun olderModelArchiveHasNoBalanceRuleOrGenerationParameters() = withDatabase { path ->
        val legacy = ByteArrayOutputStream()
        reopen(path) { state ->
            val model = ChatModel("chat", "old", "test", 8192, 512)
            state.configureModel(model.item(""), ChatService("old", "Old", "https://example.com/v1", "fixture"), model)
            ZipInputStream(state.archive(BackupGroup.Models).inputStream()).use { input ->
                ZipOutputStream(legacy).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "Models/service") {
                            val row = """{"id":"old","name":"Old","url":"https://example.com/v1","requiresKey":"1","protocol":"ChatCompletions"}"""
                            output.write(row.encodeToByteArray())
                        } else if (entry.name == "Models/model_config") {
                            val row = """{"id":"chat","service":"old","model":"test","capacity":"8192","maxOutput":"512"}"""
                            output.write(row.encodeToByteArray())
                        } else input.copyTo(output)
                    }
                }
            }
        }
        reopen("$path.old") { state ->
            val backup = DataBackup { legacy.toByteArray().inputStream() }
            assertTrue(state.importData(backup, backup.options))
            assertNull(state.library.services.getValue("old").balanceRule)
            assertTrue(state.library.configs.getValue("chat").generation.isEmpty())
        }
    }

    @Test
    fun fullBackupSupportsPartialRestoreAndOmitsCredentials() = withDatabase { path ->
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            state.retryCount(4)
            val image = LibraryImage.Bytes(byteArrayOf(1, 2, 3))
            val book = WorldBook("testBook", "世界", listOf(WorldEntry(text = "测试内容")), cover = image)
            assertTrue(state.saveBook(book, setOf("Lan"), global = true))
            assertTrue(state.savePersona(Persona("testPersona", "新身份", avatar = image), true, listOf(book.id)))
            val service = ChatService("test", "Example", "https://example.com/v1", "private-key")
            val model = ChatModel("example", service.id, "chat", 8192, 1024)
            state.configureModel(model.item("Test"), service, model)
            state.copyPreset(state.library.preset(0), "备份预设")
            bytes = state.archive(*BackupGroup.entries.toTypedArray())
        }
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (zip.nextEntry != null) {
                val text = zip.readBytes().decodeToString()
                assertFalse(text.contains("private-key") || text.contains("credential") || text.contains("apiKey"))
            }
        }
        val backup = DataBackup { bytes.inputStream() }
        reopen(path) { state ->
            assertTrue(state.importData(backup, backup.options.filterKeys { it == BackupGroup.Models }))
            assertEquals("private-key", state.library.services.getValue("test").key)
        }
        val target = "$path.new"
        reopen(target) { state ->
            assertTrue(state.importData(backup, backup.options.filterKeys { it == BackupGroup.Preferences }))
            assertEquals(Appearance.Dark, state.appearance)
            assertEquals(1, state.chats.size)
            assertTrue(state.library.services.isEmpty())
            assertTrue(state.importData(backup, backup.options))
            assertTrue(state.library.services.getValue("test").needsKey)
            assertTrue(state.library.presets.any { it.title == "备份预设" })
        }
        reopen(target) { state ->
            assertEquals(4, state.library.retries)
            assertEquals("chat", state.library.configs.getValue("example").modelId)
            val book = state.library.worldBooks.getValue("testBook")
            assertContentEquals(byteArrayOf(1, 2, 3), book.cover?.read())
            assertEquals("测试内容", book.entries.single().text)
            assertEquals(setOf("Lan"), state.library.owners(book.id))
            assertEquals("testPersona", state.library.defaultPersona)
            assertEquals(listOf(book.id), state.library.personaBooks["testPersona"])
            assertContentEquals(byteArrayOf(1, 2, 3), state.library.profiles.getValue("testPersona").avatar?.read())
            assertTrue(state.chats.size > 1)
        }
    }

    @Test
    fun invalidInactivePresetRollsBackImport() = withEmptyDatabase { path ->
        reopen(path) { it.copyPreset(it.current.preset, "备用") }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("UPDATE prompt_setting SET blocks='[' WHERE title='备用'")
        }
        lateinit var bytes: ByteArray
        reopen(path) { state ->
            bytes = state.archive(BackupGroup.Presets)
            assertTrue(state.deletePreset(state.library.presets.single { it.title == "备用" }))
        }
        reopen(path) { state ->
            val backup = DataBackup { bytes.inputStream() }
            assertFalse(state.importData(backup, backup.options))
        }
        reopen(path) { state -> assertTrue(state.library.presets.none { it.title == "备用" }) }
    }

    @Test
    fun truncatedArchiveRollsBackPreferencesAndChats() = withDatabase { path ->
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            val bytes = state.archive(BackupGroup.Preferences, BackupGroup.Chats, BackupGroup.Characters)
            val backup = DataBackup { bytes.inputStream(0, bytes.size / 3) }
            state.changeAppearance(Appearance.Light)
            val count = state.chats.size
            assertFalse(state.importData(backup, backup.options))
            assertEquals(Appearance.Light, state.appearance)
            assertEquals(count, state.chats.size)
        }
        reopen(path) { state ->
            assertEquals(Appearance.Light, state.appearance)
            assertEquals(1, state.chats.count { it.title == "东岸来信" })
        }
    }

    @Test
    fun restoredPresetUsesDefaultScriptPermission() = withDatabase { path ->
        reopen(path) { state ->
            val preset = state.copyPreset(state.current.preset, "海图")
            state.plugins.allowPresetScripts(preset.id, false)
            val bytes = state.archive(BackupGroup.Presets, BackupGroup.Preferences)
            val backup = DataBackup { bytes.inputStream() }
            assertTrue(state.importData(backup, backup.options))
            assertTrue(state.plugins.presetPermission(preset.id))
        }
    }

    @Test
    fun defaultsRestoreWithoutChangingOtherGroups() = withEmptyDatabase { path ->
        reopen(path) { state ->
            val bytes = state.archive(BackupGroup.Preferences)
            val backup = DataBackup { bytes.inputStream() }
            state.changeAppearance(Appearance.Dark)
            state.retryCount(7)
            state.copyPreset(state.library.preset(0), "保留")
            assertFailsWith<IllegalArgumentException> { state.importData(backup, backup.options.filterKeys { it == BackupGroup.Chats }) }
            assertTrue(state.importData(backup, backup.options))
            assertEquals(Appearance.System, state.appearance)
            assertEquals(1, state.library.retries)
            assertTrue(state.library.presets.any { it.title == "保留" })
        }
    }

    @Test
    fun individualItemsFilterBothArchiveAndRestore() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        reopen(path) { state ->
            state.changeAppearance(Appearance.Dark)
            state.retryCount(5)
            val choices = state.backupOptions()
            val selected = mapOf(
                BackupGroup.Preferences to choices.getValue(BackupGroup.Preferences).filterKeys { it == "display" },
                BackupGroup.Books to choices.getValue(BackupGroup.Books).filterKeys { it == "port" },
                BackupGroup.Characters to choices.getValue(BackupGroup.Characters).filterKeys { it == "Lan" || it == "Nan" },
                BackupGroup.Chats to choices.getValue(BackupGroup.Chats).filterValues { it == "东岸来信" }
            )
            assertTrue(state.exportData(selected, out))
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        assertEquals(setOf("port"), backup.options.getValue(BackupGroup.Books).keys)
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (zip.nextEntry != null) {
                val text = zip.readBytes().decodeToString()
                assertFalse("知夏" in text || "信使行会" in text || "末班渡船" in text || "retries" in text)
            }
        }
        reopen("$path.other") { state ->
            state.retryCount(3)
            val roles = backup.options.getValue(BackupGroup.Characters)
            val selected = backup.options.toggle(BackupGroup.Characters, roles, "Nan")
            assertTrue(state.importData(backup, selected))
            assertEquals(Appearance.Dark, state.appearance)
            assertEquals(3, state.library.retries)
            assertEquals("阿岚", state.library.role("Lan").title)
            assertNull(state.library.name("Nan"))
            assertEquals(setOf("Lan"), state.library.owners("port"))
            assertEquals(2, state.chats.size)
        }
    }

    @Test
    fun exportKeysOnlyForSelectedServicesAndKeepExistingKeys() = withEmptyDatabase { path ->
        val out = ByteArrayOutputStream()
        reopen(path) { state ->
            for (id in listOf("first", "second")) {
                val service = ChatService(id, id, "https://$id.example.com/v1", "$id-secret")
                val model = ChatModel("model-$id", id, "chat", 8192, 1024)
                state.configureModel(model.item(id), service, model)
            }
            val models = state.backupOptions().getValue(BackupGroup.Models).filterKeys { it == "model-first" }
            assertTrue(state.exportData(mapOf(BackupGroup.Models to models), out, includeKeys = true))
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        reopen("$path.new") { state ->
            assertTrue(state.importData(backup, backup.options))
            val service = state.library.services.values.single()
            assertEquals("first-secret", service.key)
            state.updateService(ChatService(service.id, service.name, service.url, "local-secret"))
            assertTrue(state.importData(backup, backup.options))
            assertEquals("local-secret", state.library.services.values.single().key)
        }
    }
}
