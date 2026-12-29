package io.github.kineks0_0.luminaweave.app.prompt

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.preset.chatJson
import io.github.kineks0_0.luminaweave.data.local.preset.readPromptSettings
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*

class PromptPresetTest {
    private val role = Role("port-guide", "向导", openings = listOf("天亮了"), examples = "钟楼见")
    private val book = WorldBook("map", "地图", listOf(WorldEntry("东岸", "去栈桥", listOf("码头"))))
    private val standard = PromptPreset.Standard
    private val note = PromptBlock(BlockType.Text, title = "附注", text = "{{USER}}，请用第一人称。")

    @Test
    fun draftsRecoverWithoutChangingActiveOrder() = withDatabase { path ->
        val draft = PromptDraft(PresetModule.Chat, "test", "新提示词", "", PromptRole.User)
        reopen(path) { state ->
            val settings = state.library.settingsFor(standard)
            val pending = draft.save(settings)
            assertEquals(settings.blocks, pending.blocks)
            assertTrue(pending.texts.none { it.id == draft.id })
            assertTrue(state.savePresetEdit(standard, pending))
        }
        reopen(path) { state ->
            val pending = state.library.settingsFor(standard)
            assertEquals(draft, pending.drafts.single())
            val valid = draft.copy(text = "第一版").save(pending)
            assertTrue(valid.drafts.isEmpty())
            val second = draft.copy(text = "第二版").save(valid)
            val block = second.blocks.single(draft::matches)
            assertEquals("第二版", block.text)
            assertEquals(PromptRole.User, block.role)
            assertEquals(block, draft.save(second).blocks.single(draft::matches))
            assertEquals(second, draft.clear(draft.save(second)))
        }
    }

    @Test
    fun editsShareBodyButKeepRoleAndDraftLocal() {
        val settings = standard.defaults
        val entry = settings.replyBlocks.last().entry!!
        val draft = PromptDraft(PresetModule.Reply, entry.id, entry.title, "", PromptRole.Assistant)
        val pending = draft.save(settings)
        assertEquals(settings.replyBlocks, pending.replyBlocks)
        val saved = draft.copy(text = "只输出一行").save(pending)
        assertEquals("只输出一行", saved.suffixBlocks.last().text)
        assertEquals(PromptRole.Assistant, saved.replyBlocks.last().role)
        assertEquals(settings.suffixBlocks.last().role, saved.suffixBlocks.last().role)
        assertTrue(saved.drafts.isEmpty())
    }

    @Test
    fun freshLibraryContainsOnlyStandardAndLightPresets() = withEmptyDatabase { path ->
        reopen(path) { state ->
            assertEquals(listOf(standard, PromptPreset.Light), state.library.presets.toList())
            assertEquals(standard, state.current.preset)
        }
    }

    @Test
    fun startupOnlyDecodesCurrentPresetOffTheCallingThread() = withDatabase { path ->
        val store = ChatStore(path)
        val state = AppState(false, store)
        try {
            val saved = checkNotNull(store.loaded.await())
            val library = saved.library
            val light = PromptPreset.Light
            library.presetIds[saved.chats.first().id] = light.id
            val caller = Thread.currentThread()
            var decodedOn: Thread? = null
            library.settings[light.id] = lazy {
                decodedOn = Thread.currentThread()
                light.defaults
            }
            library.settings[standard.id] = lazy { standard.defaults }
            state.restore()
            assertEquals(StartupState.Ready, state.startup)
            assertEquals(light, state.current.preset)
            assertNotSame(caller, assertNotNull(decodedOn))
            assertFalse(library.settings.getValue(standard.id).isInitialized())
        } finally {
            store.closeAfter(state)
        }
    }

    @Test
    fun modulesShareTextButKeepSeparateRolesAndIndependentCopies() = withDatabase { path ->
        val text = PromptText("时态", "使用现在时。")
        val shared = standard.defaults.attach(text, PresetModule.Chat, PromptRole.Assistant).attach(text, PresetModule.Compression)
        assertSame(shared, shared.attach(text, PresetModule.Chat))
        assertEquals(BlockType.Turn, shared.blocks.last().type)
        val index = shared.blocks.indexOfFirst { it.entry == text }
        val edited = shared.replaceBlock(index, shared.blocks[index].copy(entry = text.copy(text = "使用过去时。")), PresetModule.Chat)
        val copied = PromptPreset.Light.defaults.copyText(edited.texts.single { it.id == text.id }, PresetModule.Chat, edited)
        assertNotEquals(text.id, copied.blocks.single { it.entry != null }.entry!!.id)
        assertEquals(PromptRole.Assistant, copied.blocks.single { it.entry != null }.role)
        reopen(path) { state ->
            state.updatePreset(standard, edited)
            state.updatePreset(PromptPreset.Light, copied)
        }
        reopen(path) { state ->
            val light = state.library.settings.getValue(PromptPreset.Light.id)
            assertFalse(light.isInitialized())
            assertEquals(copied, state.library.settingsFor(PromptPreset.Light))
            assertTrue(light.isInitialized())
            val saved = state.library.settingsFor(standard)
            assertEquals(edited, saved)
            val chat = state.current.buildPrompt(input = "现在呢")
            assertEquals("assistant", chat.single { it.text == "使用过去时。" }.role)
            assertEquals("user", saved.compression.instructions().single { it.text == "使用过去时。" }.role)
            val detached = saved.detach(text.id, PresetModule.Chat).detach(text.id, PresetModule.Compression)
            assertEquals("使用过去时。", detached.unusedTexts.single().text)
            state.updatePreset(standard, detached)
        }
        reopen(path) { state ->
            val detached = state.library.settingsFor(standard)
            val restored = detached.attach(text, PresetModule.Chat)
            assertEquals("使用过去时。", restored.texts.single { it.id == text.id }.text)
            assertTrue(restored.unusedTexts.isEmpty())
            assertTrue(restored.deleteText(text).texts.none { it.id == text.id })
            assertEquals(copied, state.library.settingsFor(PromptPreset.Light))
        }
    }

    @Test
    fun predictionOnlyTextsStayLinkedAfterRestore() {
        val shared = PromptText("格式", "只输出一行")
        val unused = PromptText("备用", "两行")
        val block = PromptBlock(BlockType.Text, entry = shared)
        val settings = PromptSettings(
            blocks = listOf(PromptBlock(BlockType.Turn)),
            replyBlocks = listOf(block),
            suffixBlocks = listOf(block.copy(enabled = false)),
            unusedTexts = listOf(unused)
        )
        val restored = readPromptSettings(settings.chatJson(), 100, true, 20, null)
        assertEquals(settings, restored)
        assertSame(restored.replyBlocks.single().entry, restored.suffixBlocks.single().entry)
        assertEquals(listOf(shared, unused), restored.texts)
    }

    @Test
    fun togglesAndRolesAreLocalToEachModuleAndDeletingRemovesBothReferences() {
        val entry = PromptText("格式", "分段")
        val shared = standard.defaults.attach(entry, PresetModule.Chat).attach(entry, PresetModule.Compression, PromptRole.Assistant)
        val index = shared.blocks.indexOfFirst { it.entry == entry }
        val disabled = shared.replaceBlock(index, shared.blocks[index].copy(enabled = false), PresetModule.Chat)
        assertTrue(PromptPlan(role, null, emptyList(), "输入", emptyList(), disabled).compose().parts.none { it.text == entry.text })
        assertEquals("assistant", disabled.compression.instructions().last().role)
        assertEquals(standard.defaults, disabled.deleteText(entry))
    }

    @Test
    fun movableTurnStaysUniqueOnRetryAndCustomRolesDoNotTriggerBooks() {
        val text = PromptText("提示", "码头")
        val settings = standard.defaults.attach(text, PresetModule.Chat, PromptRole.User)
        val moved = settings.move(settings.blocks.lastIndex, 0)
        val order = listOf(PromptBlock(BlockType.Turn, enabled = false)) + moved.blocks
        val normalized = moved.withBlocks(order, PresetModule.Chat)
        assertEquals(moved, normalized)
        val path = listOf(ChatMessage(1, 0, true, "重试"))
        val parts = PromptPlan(role, null, path, "", listOf(book), normalized).compose().parts
        assertEquals("重试", parts.first().text)
        assertEquals(1, parts.count { it.dialogue })
        assertEquals("user", parts.last().role)
        assertEquals(PromptPurpose.Fixed, parts.last().purpose)
        assertTrue(parts.none { it.text == "去栈桥" })
    }

    @Test
    fun versionElevenKeepsInlineTextsSeparateAndRestoresRequestPurposes() = withDatabase { path ->
        var chatId = 0
        reopen(path) { state ->
            state.current.draft = "待发送"
            chatId = state.current.id
            state.updatePreset(standard, standard.defaults)
        }
        BundledSQLiteDriver().open(path).use { db ->
            val order = """[{"type":"Text","title":"同名","enabled":true,"text":"正文"}]"""
            db.execSQL("""UPDATE prompt_setting SET blocks='$order', compression='{"useSnapshot":true,"blocks":$order}'""")
            db.execSQL("ALTER TABLE request_part DROP COLUMN purpose")
            db.execSQL("""INSERT INTO request_part(chat,position,node,sentAt,role,body,source,speaker,origins) VALUES
                ($chatId,0,2,1,'system','设定','角色设定','','{}'),
                ($chatId,1,2,1,'assistant','开场白','消息 1','','{}'),
                ($chatId,2,2,1,'user','重试','消息 2','','{}')""")
            db.execSQL("PRAGMA user_version = 11")
        }
        reopen(path) { state ->
            val settings = state.library.settingsFor(standard)
            assertEquals(standard.defaults.texts.size + 2, settings.texts.size)
            assertEquals(BlockType.Turn, settings.blocks.last().type)
            assertEquals("system", state.current.buildPrompt(input = "继续").first().role)
            assertEquals("user", settings.compression.instructions().single().role)
            assertEquals(listOf(PromptPurpose.Fixed, PromptPurpose.History, PromptPurpose.Turn),
                state.current.lastRequest!!.parts.map { it.purpose })
        }
    }

    @Test
    fun editedLayoutIsSharedWithoutScanningSystemTextOrDuplicatingTheTurn() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.saveBook(book))
            assertTrue(state.saveCharacter(CharacterDraft(role, listOf(book.id)), true))
            val first = state.current
            state.start(role)
            val second = state.current
            val layout = standard.defaults.blocks.map { block ->
                when (block.type) {
                    BlockType.Main -> block.copy(mainText = "{{char}}在码头。")
                    BlockType.Examples -> block.copy(enabled = false)
                    else -> block
                }
            }.toMutableList().apply { add(lastIndex, note) }
            val settings = PromptSettings(layout).move(layout.indexOfFirst { it.type == BlockType.Books }, 1)
            state.updatePreset(standard, settings)
            for (chat in listOf(first, second)) {
                chat.draft = "出发"
                assertEquals("向导在码头。", chat.preview.parts.first().text)
                assertTrue(chat.preview.parts.none { it.text == "去栈桥" || it.source == "示例对话" })
                chat.draft = "去码头"
                val preview = chat.promptPlan().compose(debug = true)
                assertEquals(chat.preview.parts, preview.parts)
                assertEquals("去栈桥", preview.parts[1].text)
                assertEquals("角色与身份", preview.parts[2].source)
                assertEquals(1, preview.parts.count { it.text == "去码头" })
                val turn = preview.parts.indexOfLast { it.purpose == PromptPurpose.Turn }
                assertEquals(listOf("小雨，请用第一人称。", "去码头"), preview.parts.slice(turn - 1..turn).map { it.text })
                assertEquals("文本片段 · 附注", preview.traces.single { it.position == turn - 1 }.source)
            }
        }
        reopen(path) { state ->
            assertEquals(note, state.library.settingsFor(standard).blocks.last { it.type == BlockType.Text })
            assertEquals("去栈桥", state.current.preview.parts[1].text)
            state.updatePreset(standard, standard.defaults)
            assertTrue(state.current.preview.parts.none { it.source == "主提示词" || it.source.startsWith("文本片段") })
        }
    }

    @Test
    fun copyingRenamingAndDeletingPreservesIndependentSelections() = withDatabase { path ->
        reopen(path) { state ->
            val custom = state.copyPreset(standard, "叙事")
            val edited = state.library.settingsFor(custom)
            state.updatePreset(custom, edited.copy(blocks = edited.blocks + note, historyLimit = 5))
            assertEquals(standard, state.current.preset)
            assertEquals(custom, state.library.preset(0))
            assertTrue(state.library.settingsFor(standard).blocks.none { it == note })
            state.start(Role.Lan)
            assertEquals(custom, state.current.preset)
            state.renamePreset(custom, "第一人称")
            assertEquals("第一人称", state.current.preset.title)
        }
        reopen(path) { state ->
            val active = state.current.preset
            assertEquals("第一人称", active.title)
            assertEquals(active, state.library.preset(0))
            assertEquals(5, state.library.settingsFor(active).historyLimit)
            assertTrue(state.current.buildPrompt().any { it.source == "文本片段 · 附注" })
            assertFalse(state.deletePreset(standard))
            assertTrue(state.deletePreset(active))
        }
        reopen(path) { state ->
            assertEquals(PromptPreset.builtIns, state.library.presets.toList())
            assertEquals(standard, state.current.preset)
            assertEquals(standard, state.library.preset(0))
        }
    }

    @Test
    fun upgradeChangesOnlyTheOriginalCompressionInstruction() = withDatabase { path ->
        val old = "将已有摘要和后续对话合并为一份简洁的累计摘要，保留人物关系、约定、关键事件与未决事项。只输出摘要，不续写对话。"
        val main = PromptBlock(BlockType.Main, enabled = false, text = old)
        val extra = note.copy(entry = note.entry!!.copy(text = old))
        reopen(path) { state ->
            val settings = standard.defaults.copy(compression = CompressionPreset(false, listOf(extra, main)))
            state.updatePreset(standard, settings)
        }
        reopen(path) { state ->
            val saved = state.library.settingsFor(standard).compression
            assertEquals(CompressionPreset(false, listOf(extra, main.copy(mainText = DefaultCompressionInstruction))), saved)
        }
    }

    @Test
    fun compressionOrderAndSwitchesBelongToTheSelectedPreset() = withDatabase { path ->
        val custom = CompressionPreset(useSnapshot = false, blocks = listOf(
            PromptBlock(BlockType.Main, text = "记录约定。"), note,
            PromptBlock(BlockType.Text, enabled = false, title = "备用", text = "列出地名。")
        ))
        reopen(path) { state ->
            val edited = standard.defaults.copy(compression = custom).move(1, 0, PresetModule.Compression)
            state.updatePreset(standard, edited)
            val copy = state.copyPreset(standard, "记事")
            state.selectPreset(copy)
            state.updatePreset(standard, standard.defaults)
            assertEquals(standard.defaults.blocks, edited.blocks)
            assertTrue(state.current.preview.parts.none { "记录约定" in it.text || "第一人称" in it.text })
        }
        reopen(path) { state ->
            val preset = state.current.preset
            assertEquals("记事", preset.title)
            val settings = state.library.settingsFor(preset)
            assertEquals(standard.defaults.blocks, settings.blocks)
            assertEquals(custom.copy(blocks = listOf(note, custom.blocks.first(), custom.blocks.last())), settings.compression)
            assertEquals(listOf(note.text, "记录约定。"), settings.compression.instructions().map { it.text })
            assertEquals(standard.defaults, state.library.settingsFor(standard))
        }
    }

    @Test
    fun oldPresetSettingsSurviveUpgradeAndFirstEdit() = withDatabase { path ->
        reopen(path) {
            it.current.draft = "待发送"
            it.selectPreset(PromptPreset.Light)
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE prompt_setting DROP COLUMN title")
            db.execSQL("ALTER TABLE request_part DROP COLUMN purpose")
            db.execSQL("ALTER TABLE service DROP COLUMN protocol")
            db.execSQL("ALTER TABLE prompt_setting DROP COLUMN compression")
            db.execSQL("ALTER TABLE prompt_setting DROP COLUMN keepRecent")
            db.execSQL("ALTER TABLE prompt_setting DROP COLUMN blocks")
            db.execSQL("INSERT INTO prompt_setting VALUES('Light',1,0,1,1,5,14)")
            db.execSQL("PRAGMA user_version = 7")
        }
        reopen(path) { state ->
            val settings = state.library.settingsFor(state.current.preset)
            assertEquals(PromptSettings(persona = false, historyLimit = 14), settings)
            state.updatePreset(state.current.preset, settings.copy(blocks = settings.blocks + note))
        }
        reopen(path) { state ->
            val settings = state.library.settingsFor(PromptPreset.Light)
            assertFalse(settings.persona)
            assertEquals(14, settings.historyLimit)
            assertEquals(note, settings.blocks.last())
            assertTrue(settings.usesBooks)
        }
    }

    @Test
    fun historySwitchExcludesOldKeywordsButKeepsTheCurrentTurnOnRetry() {
        val blocks = standard.defaults.blocks.map { block ->
            if (block.type == BlockType.History) block.copy(enabled = false) else block
        }
        val settings = PromptSettings(blocks)
        val path = listOf(ChatMessage(1, 0, true, "码头"))
        fun parts(input: String) = PromptPlan(role, null, path, input, listOf(book), settings).compose().parts
        assertTrue(parts("晚安").none { it.text == "去栈桥" || it.text == "码头" })
        assertEquals(listOf("去栈桥", "码头"), parts("").takeLast(2).map { it.text })
    }
}
