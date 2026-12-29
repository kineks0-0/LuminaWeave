package io.github.kineks0_0.luminaweave.app.library

import androidx.compose.runtime.snapshots.Snapshot
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.data.local.library.StoredList
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPlan
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class LibraryTest {
    @Test
    fun loadingStoredScriptsDoesNotReenterTheSameCalculation() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.last()
            assertFalse(assertIs<StoredList<*>>(chat.role.scripts).parsed)
            val event = async { chat.scripts }
            assertTrue(chat.scripts.isEmpty())
            assertTrue(event.await().isEmpty())
        }
    }

    @Test
    fun overwriteKeepsHistoryAndAvatarButReplacesCardAndLinks() = withDatabase { path ->
        val old = readCharacterCard("""{"name":"灯塔","first_mes":"日出","alternate_greetings":["午后"],
            "character_book":{"name":"岛屿","entries":[]}}""".encodeToByteArray())
        val avatar = LibraryImage.Bytes(byteArrayOf(1, 2))
        val updated = readCharacterCard("""{"name":"灯塔","first_mes":"日落","description":"守塔人",
            "extensions":{"regex_scripts":[{"findRegex":"海","placement":[1]}]}}""".encodeToByteArray())
        val id = old.role.id
        val book = assertNotNull(old.book)
        reopen(path) { state ->
            assertTrue(state.saveCharacter(old.copy(role = old.role.copy(avatar = avatar)), true))
            state.sendFirstMessage()
            state.current.selectOpening(1)
            assertEquals(2, state.current.branches.size)
        }
        reopen(path) { state ->
            assertTrue(state.saveCharacter(updated.overwrite(state.library.role(id)), false))
            assertTrue(state.library.owners(book.id).isEmpty())
            assertEquals("午后", state.current.messages.single().text)
        }
        reopen(path) { state ->
            val role = state.library.role(id)
            assertEquals(updated.role.originalJson, role.originalJson)
            assertEquals("守塔人", role.bio)
            assertEquals("海", role.scripts.single().find)
            assertContentEquals(avatar.read(), role.avatar?.read())
            assertTrue(book.id in state.library.worldBooks)
            assertTrue(state.library.owners(book.id).isEmpty())
            assertEquals(2, state.current.branches.size)
            assertEquals("午后", state.current.messages.single().text)
            state.start(role)
            assertEquals("日落", state.current.messages.single().text)
            assertTrue(state.saveCharacter(updated.copy(linkedBooks = listOf(book.id)).overwrite(role), false))
            assertEquals(setOf(id), state.library.owners(book.id))
        }
    }


    @Test
    fun imageReferencesSurviveTextEditsAndCanBeReplacedOrRemoved() = withEmptyDatabase { path ->
        val avatar = LibraryImage.Bytes(byteArrayOf(1, 2))
        val cover = LibraryImage.Bytes(byteArrayOf(3))
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role.copy(avatar = avatar)), false))
            assertTrue(state.savePersona(profile))
            assertTrue(state.saveBook(WorldBook("port", "港口", cover = cover)))
        }
        reopen(path) { state ->
            val saved = state.library.role(role.id)
            val openings = assertIs<StoredList<String>>(saved.openings)
            assertFalse(openings.parsed)
            assertEquals(role.openings, saved.openings)
            assertTrue(openings.parsed)
            val persona = state.library.profiles.getValue(profile.id)
            val book = state.library.worldBooks.getValue("port")
            assertIs<LibraryImage.Stored>(saved.avatar)
            assertIs<LibraryImage.Stored>(persona.avatar)
            assertIs<LibraryImage.Stored>(book.cover)
            assertTrue(state.saveCharacter(CharacterDraft(saved.copy(title = "新信使")), false))
            assertTrue(state.savePersona(persona.copy(bio = "新的简介")))
            assertTrue(state.saveBook(book.copy(title = "新港口")))
        }
        reopen(path) { state ->
            val saved = state.library.role(role.id)
            val persona = state.library.profiles.getValue(profile.id)
            val book = state.library.worldBooks.getValue("port")
            assertContentEquals(avatar.data, saved.avatar?.read())
            assertContentEquals(profile.avatar?.read(), persona.avatar?.read())
            assertContentEquals(cover.data, book.cover?.read())
            assertTrue(state.saveCharacter(CharacterDraft(saved.copy(avatar = cover)), false))
            assertTrue(state.savePersona(persona.copy(avatar = null)))
            assertTrue(state.saveBook(book.copy(cover = null)))
        }
        reopen(path) { state ->
            assertContentEquals(cover.data, state.library.role(role.id).avatar?.read())
            assertNull(state.library.profiles.getValue(profile.id).avatar)
            assertNull(state.library.worldBooks.getValue("port").cover)
        }
    }

    @Test
    fun booksParseOnFirstUseAndKeepEditedEntries() = withEmptyDatabase { path ->
        val draft = readCharacterCard("""{"name":"船长","first_mes":"出发","character_book":{
            "name":"航线","entries":[{"content":"码头","keys":["船"]}]}}""".encodeToByteArray())
        val id = checkNotNull(draft.book).id
        reopen(path) { assertTrue(it.saveCharacter(draft, false)) }
        reopen(path) { state ->
            val book = state.library.worldBooks.getValue(id)
            val entries = assertIs<StoredList<WorldEntry>>(book.entries)
            assertEquals(id, state.matchingBooks.single().item.id)
            assertFalse(entries.parsed)
            val entry = entries.single()
            assertEquals("码头", entry.text)
            assertSame(entry, entries.single())
            assertTrue(state.saveBook(book.copy(entries = listOf(entry.copy(text = "港口")))))
        }
        reopen(path) { state ->
            val entries = assertIs<StoredList<WorldEntry>>(state.library.worldBooks.getValue(id).entries)
            assertEquals(1, entries.size)
            assertFalse(entries.parsed)
            val queued = async { entries.single() }
            val entry = entries.single()
            assertEquals("港口", entry.text)
            assertSame(entry, queued.await())
        }
    }

    @Test
    fun shelfRowsTrackEditsSearchAndDefaultProfile() {
        val state = sampleState()
        state.roleSearch = "  moon  "
        assertTrue(state.matchingRoles.isEmpty())
        val moon = Role("moon", "Moon")
        state.library.saveRole(moon, listOf("port"), null)
        assertEquals(listOf(moon), state.matchingRoles)
        assertSame(state.matchingRoles, state.matchingRoles)
        state.bookSearch = " 港城 "
        val row = state.matchingBooks.single()
        assertEquals(state.library.owners(row.item.id).size, row.owners)
        state.library.saveRole(moon.copy(title = "Sun"), emptyList(), null)
        assertTrue(state.matchingRoles.isEmpty())
        assertEquals(row.owners - 1, state.matchingBooks.single().owners)
        val profile = state.otherProfiles.first()
        val previous = state.defaultProfile
        state.selectPersona(profile.item, asDefault = true)
        assertEquals(profile, state.defaultProfile)
        assertFalse(profile in state.otherProfiles)
        assertTrue(previous in state.otherProfiles)
    }

    private val role = Role("messenger", "信使", openings = listOf("{{user}}，码头见", "{{user}}，钟楼见"),
        examples = "今晚停航")
    private val profile = Persona(name = "小川", bio = "船长", avatar = LibraryImage.Bytes(byteArrayOf(1, 2)))

    @Test
    fun switchingOpeningsDuringTavernReadKeepsTheHistoryPersona() = runBlocking(Dispatchers.Default) {
        val state = AppState(false)
        state.plugins.loadFrontend()
        val port = Branch(1, listOf(ChatMessage(1, 0, false, "码头"), ChatMessage(2, 1, true, "出发")), opening = 0)
        val tower = Branch(2, listOf(ChatMessage(3, 0, false, "钟楼")), opening = 1)
        val chat = state.createChat(role, "", "", listOf(port, tower))
        state.chats.add(0, chat)
        chat.select(port, 1)
        state.selectPersona(profile.item)
        chat.selectOpening(1)
        val session = TavernSession(state)

        // 后台已经选中钟楼分支，读取消息时主线程切回码头的历史节点。
        Snapshot.observe(readObserver = {
            if (it === tower.messages) runBlocking(Dispatchers.Main) { chat.selectOpening(0) }
        }) { assertNotNull(session.draft) }

        assertSame(port, chat.active)
        assertEquals(profile.id, state.library.persona(chat))
        assertEquals(listOf(1), chat.messages.map { it.id })
    }

    @Test
    fun differentOpeningsKeepDraftPositionAndPersonaAcrossRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            val chat = state.current
            val count = state.chats.size
            val start = chat.messages.single()
            assertTrue(state.savePersona(profile, asDefault = true))
            assertEquals("rain", state.library.persona(chat))
            state.selectPersona(profile.item)
            chat.draft = "港口"
            chat.send(this)
            chat.stop()
            chat.select(chat.active, start.id)
            chat.draft = "旧节点的草稿"
            chat.selectOpening(1)
            assertEquals("小雨，钟楼见", chat.messages.single().text)
            assertEquals("rain", state.library.persona(chat))
            assertTrue(chat.draft.isEmpty())
            chat.draft = "钟楼的草稿"
            chat.selectOpening(1)
            assertEquals(2, chat.branches.size)
            assertEquals(count, state.chats.size)
            assertFalse(chat.generating)
            assertTrue(state.savePersona(profile.copy(bio = "领航员")))
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(1, chat.active.opening)
            assertEquals("钟楼的草稿", chat.draft)
            assertContentEquals(profile.avatar?.read(), state.library.profiles[profile.id]?.avatar?.read())
            chat.selectOpening(0)
            assertTrue(chat.inHistory)
            assertEquals("小雨，码头见", chat.messages.single().text)
            assertEquals("旧节点的草稿", chat.draft)
            assertContains(chat.buildPrompt().first().text, "小川。领航员")
            state.selectPersona(state.library.profiles.getValue("ink").item)
            chat.selectOpening(1)
            assertEquals("rain", state.library.persona(chat))
            chat.selectOpening(0)
            assertEquals("ink", state.library.persona(chat))
            chat.returnToOrigin()
            assertEquals("港口", chat.messages.last().text)
            assertEquals(profile.id, state.library.persona(chat))
            state.start(role)
            assertEquals("小川，码头见", state.current.messages.single().text)
            assertTrue(state.delete(profile.item, state.library.profiles.getValue("boat").item))
        }
        reopen(path) { state ->
            assertNull(state.library.profiles[profile.id])
            assertEquals("boat", state.library.defaultPersona)
            assertEquals("小川，码头见", state.current.messages.single().text)
            assertContains(state.current.buildPrompt().first().text, "林舟")
        }
    }

    @Test
    fun addingAnOpeningKeepsTheOriginalConversationAndLaterEditsDoNotRewriteIt() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            chat.draft = "原来的消息"
            chat.send(this)
            chat.stop()
            val assistant = chat.role.copy(openings = listOf("第一版"))
            assertTrue(state.saveCharacter(CharacterDraft(assistant), false))
            chat.selectOpening(0)
            assertEquals("第一版", chat.messages.single().text)
            assertTrue(state.saveCharacter(CharacterDraft(assistant.copy(openings = listOf("第二版"))), false))
            chat.selectOpening(-1)
            assertEquals("原来的消息", chat.messages.single().text)
            chat.selectOpening(0)
            assertEquals("第一版", chat.messages.single().text)
        }
        reopen(path) { state ->
            assertEquals("第一版", state.current.messages.single().text)
            state.start(state.current.role)
            assertEquals("第二版", state.current.messages.single().text)
        }
    }

    @Test
    fun savingAnEditedOpeningDoesNotForkUntilSelectedAndDeletingPreservesItsStory() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            val chat = state.current
            state.sendFirstMessage()
            chat.draft = "在码头等"
            chat.selectOpening(1)
            val changed = CharacterDraft(role).withOpening("{{USER}}，灯塔见")
            assertTrue(state.saveCharacter(changed, false))
            assertEquals(2, chat.branches.size)
            assertEquals(listOf("小雨，灯塔见", "小雨，钟楼见", "小雨，码头见"), chat.openings.map(chat::openingText))
            val ids = chat.role.openingIds
            state.selectPersona(state.library.profiles.getValue("boat").item)
            assertTrue(state.saveCharacter(CharacterDraft(chat.role.copy(title = "邮差")), false))
            assertEquals(ids, chat.role.openingIds)
            chat.selectOpening(ids.first())
            assertEquals("小雨，灯塔见", chat.messages.single().text)
            assertEquals(3, chat.branches.size)
            assertTrue(state.saveCharacter(CharacterDraft(chat.role).removeOpening(0), false))
            assertEquals("小雨，灯塔见", chat.messages.single().text)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(3, chat.openings.size)
            assertEquals("小雨，灯塔见", chat.messages.single().text)
            chat.selectOpening(0)
            assertEquals("在码头等", chat.draft)
            chat.selectOpening(1)
            assertEquals("boat", state.library.persona(chat))
            state.start(chat.role)
            assertEquals(listOf(1), state.current.openings)
            assertEquals("小雨，钟楼见", state.current.messages.single().text)
        }
    }

    @Test
    fun legacySenderIsResolvedBeforeTheSwitchAndDeletedProfilesStayAnonymous() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            val chat = state.current
            chat.draft = "到岸了"
            chat.send(this)
            chat.stop()
            state.selectPersona(state.library.profiles.getValue("boat").item)
            assertEquals("用户 · 小雨", chat.buildPrompt().last { it.role == "user" }.label)
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE message DROP COLUMN sender")
            db.execSQL("ALTER TABLE character_card DROP COLUMN openingIds")
            db.removeScanRules()
            db.execSQL("""UPDATE character_card SET openings='["{{user}}，灯塔见","钟楼见"]'""")
            db.execSQL("PRAGMA user_version = 3")
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(listOf("小雨，灯塔见", "钟楼见", "小雨，码头见"), chat.openings.map(chat::openingText))
            assertEquals(listOf("用户 · 小雨", "用户 · 林舟"),
                chat.buildPrompt(input = "下一句").filter { it.role == "user" }.map { it.label })
            val profiles = state.library.profiles
            assertTrue(state.delete(profiles.getValue("rain").item, profiles.getValue("boat").item))
            assertEquals("用户", chat.buildPrompt().last { it.role == "user" }.label)
        }
        reopen(path) { state ->
            assertEquals("用户", state.current.buildPrompt().last { it.role == "user" }.label)
            assertEquals("小雨，码头见", state.current.messages.first().text)
        }
    }

    @Test
    fun oldDepthAndUnmodifiedImportedFiltersMigrateOnlyOnce() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","first_mes":"码头","character_book":{"entries":[
            {"keys":["码头"],"content":"东岸","selective":true,"secondary_keys":["票","船"],"extensions":{"selectiveLogic":3}},
            {"keys":["码头"],"content":"西岸","selective":true,"secondary_keys":["密令"]}
        ]}}""".encodeToByteArray())
        val book = assertNotNull(card.book)
        reopen(path) { state ->
            assertEquals(5, state.library.scanDepth)
            assertTrue(state.saveCharacter(card, true))
            state.current.draft = "待发送"
            assertTrue(state.saveBook(book))
            state.selectPreset(PromptPreset.Light, asDefault = true)
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.removeScanRules()
            db.execSQL("UPDATE book_entry SET enabled=0,unsupported='暂不支持组合条件',originalRule='暂不支持组合条件' WHERE position=0")
            db.execSQL("UPDATE book_entry SET originalRule='暂不支持组合条件',unsupported='' WHERE position=1")
            db.execSQL("INSERT INTO prompt_setting VALUES('Standard',1,1,1,1,2,80),('Light',1,1,0,0,9,30)")
            db.execSQL("PRAGMA user_version = 5")
        }
        reopen(path) { state ->
            assertEquals(3, state.library.scanDepth)
            val migrated = state.library.worldBooks.getValue(book.id)
            assertEquals(KeyCondition.AllOf, migrated.entries.first().condition)
            assertTrue(migrated.entries.last().secondaryKeys.isEmpty())
            assertTrue(state.current.buildPrompt(input = "票").none { it.text == "东岸" })
            assertTrue(state.current.buildPrompt(input = "船票").any { it.text == "东岸" })
            val changed = migrated.entries.first().copy(scanDepth = 0)
            assertTrue(state.saveBook(migrated.copy(entries = listOf(changed))))
            state.updateScanDepth(4)
            assertTrue(state.current.buildPrompt(input = "码头船票").none { it.text == "东岸" })
        }
        reopen(path) { state ->
            assertEquals(4, state.library.scanDepth)
            val migrated = state.library.worldBooks.getValue(book.id)
            val entry = migrated.entries.single()
            assertEquals(0, entry.scanDepth)
            assertEquals(listOf("票", "船"), entry.secondaryKeys)
            assertEquals(KeyCondition.AllOf, entry.condition)
            assertTrue(state.saveBook(migrated.copy(entries = listOf(entry.copy(scanDepth = null)))))
            assertTrue(state.current.buildPrompt(input = "船票").any { it.text == "东岸" })
        }
        reopen(path) { state ->
            assertNull(state.library.worldBooks.getValue(book.id).entries.single().scanDepth)
        }
    }

    private fun SQLiteConnection.removePlacement() {
        execSQL("ALTER TABLE request_part DROP COLUMN purpose")
        execSQL("ALTER TABLE service DROP COLUMN protocol")
        execSQL("ALTER TABLE prompt_setting DROP COLUMN compression")
        execSQL("ALTER TABLE prompt_setting DROP COLUMN keepRecent")
        execSQL("ALTER TABLE prompt_setting DROP COLUMN title")
        execSQL("ALTER TABLE prompt_setting DROP COLUMN blocks")
        execSQL("ALTER TABLE book_entry DROP COLUMN insertionPosition")
        execSQL("ALTER TABLE book_entry DROP COLUMN insertionOrder")
    }

    private fun SQLiteConnection.removeScanRules() {
        removePlacement()
        execSQL("ALTER TABLE book_entry DROP COLUMN secondaryKeys")
        execSQL("ALTER TABLE book_entry DROP COLUMN keyCondition")
        execSQL("ALTER TABLE book_entry DROP COLUMN scanDepth")
    }

    @Test
    fun upgradingEditedBooksOnlyFillsInPlacementAndKeepsUserRules() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","first_mes":"渡口","character_book":{"entries":[
            {"name":"航线","keys":["码头"],"content":"东岸","position":"before_char","insertion_order":12},
            {"name":"口令","keys":["码头"],"content":"开门","extensions":{"position":1}},
            {"name":"删除","keys":["码头"],"content":"删除"}
        ]}}""".encodeToByteArray())
        val book = assertNotNull(card.book)
        val edited = book.entries.first().copy(secondaryKeys = listOf("船票"), scanDepth = 1)
        val custom = WorldEntry("自建", "自建内容", constant = true)
        reopen(path) { state ->
            assertTrue(state.saveCharacter(card, true))
            state.current.draft = "待发送"
            assertTrue(state.saveBook(book.copy(entries = listOf(edited, custom, book.entries[1]))))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.removePlacement()
            db.execSQL("PRAGMA user_version = 6")
        }
        reopen(path) { state ->
            val restored = state.library.worldBooks.getValue(book.id)
            assertEquals(listOf(edited, custom, book.entries[1]), restored.entries)
            val chat = state.current
            chat.draft = "码头"
            assertTrue(chat.preview.parts.none { it.text == "东岸" })
            chat.draft = "码头船票"
            assertEquals("东岸", chat.preview.parts.first().text)
            val moved = edited.copy(position = BookPosition.Default, insertionOrder = 0.0)
            assertTrue(state.saveBook(restored.copy(entries = listOf(moved, custom))))
            assertEquals("角色与身份", chat.preview.parts.first().source)
            assertEquals(listOf("东岸", "自建内容"), chat.preview.parts.drop(1).take(2).map { it.text })
        }
        reopen(path) { state ->
            val stored = state.library.worldBooks.getValue(book.id)
            assertEquals(BookPosition.Default, stored.entries.first().position)
            assertEquals(0.0, stored.entries.first().insertionOrder)
            assertNull(stored.entries.last().insertionOrder)
            assertEquals(book.originalJson, stored.originalJson)
        }
    }

    @Test
    fun sharedBookEditsAndLinksPreserveTheImportedRule() = withDatabase { path ->
        val draft = readCharacterCard("""{"name":"渡船","first_mes":"码头","character_book":{
            "name":"夜航","entries":[{"comment":"暗门","content":"旧仓库","keys":["码头"],
            "selective":true,"secondary_keys":["密令"],"extensions":{"delay":2}}]}}""".encodeToByteArray())
        val book = assertNotNull(draft.book)
        reopen(path) { state ->
            assertTrue(state.saveCharacter(draft, true))
            assertTrue(state.current.buildPrompt(input = "码头密令").none { it.text == "旧仓库" })
            val entry = book.entries.single().copy(keys = listOf("密令"), rules = book.entries.single().rules.copy(delay = 0))
            val edited = book.copy(entries = listOf(entry), cover = LibraryImage.Bytes(byteArrayOf(14)))
            assertTrue(state.saveBook(edited, setOf(draft.role.id, Role.Nan.id)))
            assertTrue(state.current.buildPrompt().none { it.text == "旧仓库" })
            assertEquals(1, state.current.buildPrompt(input = "密令密令").count { it.text == "旧仓库" })
        }
        reopen(path) { state ->
            val edited = state.library.worldBooks.getValue(book.id)
            assertEquals(book.originalJson, edited.originalJson)
            assertContentEquals(byteArrayOf(14), edited.cover?.read())
            assertEquals(book.entries.single().originalRule, edited.entries.single().originalRule)
            assertNull(edited.entries.single().unsupported)
            assertTrue(state.saveBook(edited, setOf(Role.Nan.id)))
            assertTrue(state.current.buildPrompt(input = "密令").none { it.text == "旧仓库" })
            state.start(Role.Nan)
            assertEquals(1, state.current.buildPrompt(input = "密令").count { it.text == "旧仓库" })
            assertTrue(state.saveBook(edited.copy(entries = emptyList())))
        }
        reopen(path) { state ->
            assertTrue(state.library.worldBooks.getValue(book.id).entries.isEmpty())
            assertEquals(setOf(Role.Nan.id), state.library.owners(book.id))
        }
    }

    @Test
    fun presetChangesAreSharedButChoosingAnotherPresetOnlyAffectsOneChat() = withDatabase { path ->
        reopen(path) { state ->
            val book = WorldBook("guide", "航线", listOf(WorldEntry("路线", "向东", constant = true)))
            assertTrue(state.saveBook(book))
            assertTrue(state.saveCharacter(CharacterDraft(role, listOf(book.id)), true))
            state.sendFirstMessage()
            val first = state.current
            state.start(role)
            val second = state.current
            assertTrue(first.buildPrompt().any { it.source == "示例对话" })
            state.updatePreset(PromptPreset.Standard, PromptSettings(examples = false))
            state.updateScanDepth(2)
            for (chat in listOf(first, second)) {
                assertTrue(chat.buildPrompt().none { it.source == "示例对话" })
                assertTrue(chat.buildPrompt().any { it.text == "向东" })
            }
            state.selectPreset(PromptPreset.Light)
            assertTrue(second.buildPrompt().none { it.text == "向东" })
            assertTrue(first.buildPrompt().any { it.text == "向东" })
            state.selectPreset(PromptPreset.Light, asDefault = true)
        }
        reopen(path) { state ->
            assertEquals(PromptPreset.Light, state.current.preset)
            assertEquals(PromptPreset.Standard, state.chats[1].preset)
            assertEquals(2, state.library.scanDepth)
            assertTrue(state.chats[1].buildPrompt().none { it.source == "示例对话" })
            state.start(role)
            assertEquals(PromptPreset.Light, state.current.preset)
        }
    }

    @Test
    fun scanDepthCountsOnlyIncludedHistoryAndEachBookContributesOnce() {
        val books = listOf("甲", "乙").map { title ->
            WorldBook(title, title, listOf(WorldEntry("地理", title, listOf("码头", "东岸"))))
        }
        val path = listOf(ChatMessage(1, 0, true, "码头"), ChatMessage(2, 1, false, "天亮了"))
        val settings = PromptSettings(character = false, persona = false, examples = false)
        fun parts(depth: Int, input: String = "", config: PromptSettings = settings) =
            PromptPlan(role, profile, path, input, books, config, scanDepth = depth).compose().parts.map { it.text }
        assertEquals(listOf("码头", "天亮了"), parts(1))
        assertEquals(listOf("甲", "乙", "码头", "天亮了"), parts(2))
        assertEquals(listOf("天亮了"), parts(2, config = settings.copy(historyLimit = 1)))
        assertEquals(listOf("码头", "天亮了", "东岸码头"), parts(0, "东岸码头"))
        assertEquals(listOf("甲", "乙", "码头", "天亮了", "东岸码头"), parts(1, "东岸码头"))
        val retry = PromptPlan(role, profile, path + ChatMessage(3, 2, true, "出发"), "", books, settings, scanDepth = 3)
        assertEquals(parts(3, "出发"), retry.compose().parts.map { it.text })
    }
}
