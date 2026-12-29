package io.github.kineks0_0.luminaweave.app.storage

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.coroutineScope
import kotlin.test.*

class StorageManagementTest {
    @Test
    fun lateLimitErrorKeepsNewDraftAndOriginalMessage() = withEmptyDatabase { path ->
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                onSent()
                started.complete(Unit)
                release.await()
                throw ChatFailure("超限", overLimit = true)
            }
        }
        reopen(path, client) { state ->
            val service = ChatService("s", "测试", "http://localhost", "")
            val model = ChatModel("m", service.id, "local", 8512, 512)
            state.configureModel(model.item("测试"), service, model)
            val original = state.current
            original.draft = "原消息"
            withTimeout(5000) {
                original.send(this)
                started.await()
                state.start(original.role)
                state.current.draft = "新草稿"
                release.complete(Unit)
            }
            assertEquals("超限", original.active.error)
            assertEquals(original, state.sessions.single())
        }
        reopen(path) { state ->
            assertEquals("新草稿", state.chats.single { it.status == ChatStatus.Draft }.draft)
            val sent = state.sessions.single()
            assertTrue(state.loadHistory(sent))
            assertEquals("原消息", sent.messages.single().text)
        }
    }

    @Test
    fun blankChatRefreshesDefaultsButWrittenDraftKeepsItsSettings() = withEmptyDatabase { path ->
        reopen(path) { state ->
            val service = ChatService("s", "测试", "http://localhost", "")
            val model = ChatModel("m", service.id, "local", 8512, 512)
            state.tab = io.github.kineks0_0.luminaweave.app.navigation.Tab.Settings
            state.configureModel(model.item("测试"), service, model)
            state.selectPreset(PromptPreset.Light, asDefault = true)
            assertTrue(state.savePersona(Persona("p", "测试身份"), true))
            state.start(Role.Assistant)
            assertEquals(model.id, state.current.memory.chatModel?.id)
            assertEquals(PromptPreset.Light, state.current.preset)
            assertEquals("p", state.library.persona(state.current))
            state.current.draft = "保留"
            state.selectPreset(PromptPreset.Standard, asDefault = true)
        }
        reopen(path) { state ->
            state.start(Role.Assistant)
            assertEquals("保留", state.current.draft)
            assertEquals(PromptPreset.Light, state.current.preset)
            assertEquals("m", state.current.memory.chatModel?.id)
            assertEquals("p", state.library.persona(state.current))
        }
    }

    @Test
    fun draftsStayPrivateUntilFirstSend() = withEmptyDatabase { path ->
        reopen(path) { state ->
            state.current.draft = "助手草稿"
            assertTrue(state.saveCharacter(CharacterDraft(Role.Lan), true))
            state.current.draft = "港口草稿"
            assertTrue(state.sessions.isEmpty())
            state.start(Role.Assistant)
            assertEquals("助手草稿", state.current.draft)
        }
        reopen(path) { state ->
            assertTrue(state.sessions.isEmpty())
            val chat = state.chats.single { it.role.id == Role.Lan.id }
            state.open(chat)
            assertEquals("港口草稿", chat.draft)
            coroutineScope { chat.send(this) }
            assertEquals(listOf(chat), state.sessions)
            state.start(chat.role)
            assertEquals("", state.current.draft)
            state.current.draft = "第二份草稿"
            chat.draft = "会话草稿"
            assertTrue(state.deleteSelection(roles = listOf(chat.role), replacement = Role.Assistant))
        }
        reopen(path) { state ->
            assertEquals("助手草稿", state.chats.single { it.status == ChatStatus.Draft }.draft)
            assertEquals("会话草稿", state.sessions.single().draft)
            assertTrue(state.chats.all { it.role == Role.Assistant })
        }
    }

    @Test
    fun clearingSessionsPreservesDraftWithoutOpeningIt() = withDatabase { path ->
        reopen(path) { state ->
            state.start(Role.Lan)
            state.current.draft = "等我"
            assertTrue(state.deleteSelection(state.sessions))
            assertNull(state.currentOrNull)
        }
        reopen(path) { state ->
            assertNull(state.currentOrNull)
            assertTrue(state.sessions.isEmpty())
            state.start(state.library.role(Role.Lan.id))
            assertEquals("等我", state.current.draft)
        }
    }

    @Test
    fun emptyLibrarySurvivesRestartAndCanStartAgain() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.deleteSelection(roles = state.library.roles.toList()))
            assertNull(state.currentOrNull)
        }
        reopen(path) { state ->
            assertTrue(state.library.roles.isEmpty())
            assertTrue(state.chats.isEmpty())
            assertTrue(state.library.profiles.isNotEmpty())
            assertTrue(state.saveCharacter(CharacterDraft(Role.Lan), true))
            assertEquals(Role.Lan.opening, state.current.messages.single().text)
        }
    }

    @Test
    fun upgradeKeepsAlternateDraftAndHidesOnlyEmptyChats() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE chat DROP COLUMN status")
            db.execSQL("""INSERT INTO branch(chat,id,tip,draft,waiting)
                SELECT id,2,0,'未发出',0 FROM chat WHERE role='Nan'""")
            db.execSQL("PRAGMA user_version=18")
        }
        reopen(path) { state ->
            assertTrue(state.sessions.any { it.role.id == "Nan" })
            val hidden = state.chats.filter { it.status == ChatStatus.Hidden }
            assertTrue(hidden.any { it.role.id == "Yuan" })
            assertTrue(hidden.none { it in state.sessions })
            assertTrue(state.deleteSelection(hidden))
        }
        reopen(path) { state -> assertTrue(state.chats.none { it.status == ChatStatus.Hidden }) }
    }

    @Test
    fun imageRemovalAndVacuumKeepCard() = withEmptyDatabase { path ->
        reopen(path) { state ->
            val image = LibraryImage.Bytes(ByteArray(1024 * 1024))
            val role = Role.Lan.copy(avatar = image)
            assertTrue(state.saveCharacter(CharacterDraft(role), false))
            val before = assertNotNull(state.storageUsage())
            assertEquals(image.data.size.toLong(), before.images[role.id])
            assertTrue(state.removeImages(listOf(role.item)))
            assertTrue(state.reclaimSpace())
            val after = assertNotNull(state.storageUsage())
            assertTrue(after.database < before.database)
            assertTrue(after.images.isEmpty())
        }
        reopen(path) { state -> assertNull(state.library.role(Role.Lan.id).avatar) }
    }

    @Test
    fun roleFailureRollsBackAllChats() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER reject_role BEFORE DELETE ON library WHEN old.id='Lan'
                BEGIN SELECT RAISE(ABORT,'keep role'); END""")
        }
        reopen(path) { state ->
            assertFalse(state.deleteSelection(roles = listOf(Role.Nan, Role.Lan)))
            assertEquals(2, state.sessions.count { it.role.id == "Lan" })
        }
        reopen(path) { state ->
            assertEquals(2, state.sessions.count { it.role.id == "Lan" })
            assertTrue(state.sessions.any { it.role.id == "Nan" })
        }
    }
}
