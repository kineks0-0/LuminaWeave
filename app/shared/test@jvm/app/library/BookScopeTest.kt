package io.github.kineks0_0.luminaweave.app.library

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.sendFirstMessage
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.ChatBooks
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.worldBookComponent
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlin.test.*

class BookScopeTest {
    private val role = Role("guide", "向导", openings = listOf("早上好", "晚上好"))
    private fun book(id: String) = WorldBook(id, id, listOf(WorldEntry("规则", id, constant = true)))
    private fun Conversation.hits() = buildPrompt().filter { it.source.startsWith("世界书") }.map { it.text }

    @Test
    fun firstSourceSetsOrderAndDuplicateSourcesOnlyChangeTheLabel() = withDatabase { path ->
        val expected = listOf("规范", "共用", "路线", "身份书", "会话书")
        reopen(path) { state ->
            val library = state.library
            for (id in expected) assertTrue(state.saveBook(book(id), global = id in expected.take(2)))
            assertTrue(state.saveCharacter(CharacterDraft(role, listOf("共用", "路线")), true))
            assertTrue(state.savePersona(library.profiles.getValue("rain"), bookIds = listOf("身份书", "共用")))
            state.updateChatBooks(ChatBooks(listOf("会话书", "共用")))
            val chat = state.current
            assertEquals(expected, chat.hits())
            val plan = chat.promptPlan()
            val debug = plan.compose(debug = true)
            val label = "世界书（全局、角色、身份、会话） · 共用 · 规则"
            val hit = debug.traces.single { it.source == label }
            assertEquals(label, debug.parts[assertNotNull(hit.position)].source)
            // 独立组件即使用了同一个 ID，也只显示自己的来源。
            val independent = worldBookComponent(listOf(book("共用")), source = "地图")
            assertEquals("地图 · 共用 · 规则", independent.evaluate(plan.input).parts.single().source)
            assertTrue(state.saveBook(book("规范").copy(title = "新规范")))
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(expected, chat.hits())
            assertEquals("全局、角色、身份、会话", state.library.bookUses(chat)[1].label)
            assertTrue(state.saveBook(book("共用"), owners = emptySet()))
            assertEquals("全局、身份、会话", state.library.bookUses(chat)[1].label)
            assertEquals(expected, chat.hits())
            state.selectPreset(PromptPreset.Light)
            assertTrue(chat.hits().isEmpty())
        }
    }

    @Test
    fun disablingBeatsEverySourceAcrossOpeningsButDoesNotAffectOtherChats() = withDatabase { path ->
        val shared = book("共享").copy(entries = book("共享").entries + WorldEntry("航线", "东岸", listOf("渡口")))
        val links = ChatBooks(listOf("共享", "专属"))
        reopen(path) { state ->
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            state.sendFirstMessage()
            assertTrue(state.saveBook(shared, setOf(role.id), global = true))
            assertTrue(state.saveBook(book("专属")))
            assertTrue(state.savePersona(state.library.profiles.getValue("rain"), bookIds = listOf("共享")))
            val chat = state.current
            chat.draft = "渡口"
            state.updateChatBooks(links)
            assertEquals(listOf("共享", "东岸", "专属"), chat.hits())
            state.updateChatBooks(links.setEnabled("共享", false))
            assertEquals(listOf("专属"), chat.hits())
            chat.selectOpening(1)
            assertEquals(listOf("专属"), chat.hits())
            state.start(role)
            state.current.draft = "渡口"
            assertEquals(listOf("共享", "东岸"), state.current.hits())
            state.open(chat)
        }
        reopen(path) { state ->
            val chat = state.current
            chat.selectOpening(0)
            assertEquals("渡口", chat.draft)
            assertEquals(listOf("专属"), chat.hits())
            val saved = state.library.chatBooks.getValue(chat.id)
            assertEquals(links, saved.setEnabled("共享", true))
            state.updateChatBooks(saved.setEnabled("共享", true))
            assertEquals(listOf("共享", "东岸", "专属"), chat.hits())
            state.updateChatBooks(ChatBooks())
            assertEquals(listOf("共享", "东岸"), chat.hits())
        }
    }

    @Test
    fun restoringAfterSwitchingPersonaDoesNotAddAChatLink() = withDatabase { path ->
        reopen(path) { state ->
            val library = state.library
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            for (id in listOf("rain", "boat")) {
                assertTrue(state.saveBook(book("书-$id")))
                assertTrue(state.savePersona(library.profiles.getValue(id), bookIds = listOf("书-$id")))
            }
            val chat = state.current
            val start = chat.messages.single()
            chat.draft = "出发"
            chat.send(this)
            chat.stop()
            chat.select(chat.active, start.id)
            state.updateChatBooks(ChatBooks(disabled = setOf("书-rain")))
            state.selectPersona(library.profiles.getValue("boat").item)
            assertEquals(listOf("书-boat"), chat.hits())
            assertTrue(library.bookUses(chat).single { it.disabled }.sources.isEmpty())
        }
        reopen(path) { state ->
            val library = state.library
            val chat = state.current
            val origin = chat.active
            chat.draft = "改走水路"
            chat.send(this)
            chat.stop()
            val fork = chat.active
            assertNotSame(origin, fork)
            assertEquals(listOf("书-boat"), chat.hits())
            chat.select(origin)
            assertTrue(chat.hits().isEmpty())
            chat.select(fork)
            state.updateChatBooks(library.chatBooks.getValue(chat.id).setEnabled("书-rain", true))
            assertEquals(listOf("书-boat"), chat.hits())
            chat.select(origin)
            assertEquals(listOf("书-rain"), chat.hits())
            assertTrue(state.delete(library.profiles.getValue("rain").item, library.profiles.getValue("boat").item))
            assertEquals(listOf("书-boat"), chat.hits())
        }
        reopen(path) { state ->
            assertNull(state.library.personaBooks["rain"])
            assertNull(state.library.chatBooks[state.current.id])
            assertTrue("书-rain" in state.library.worldBooks)
            assertEquals(listOf("书-boat"), state.current.hits())
        }
    }

    @Test
    fun deletingABookCleansAllLinksAndDeletingAChatKeepsTheBook() = withDatabase { path ->
        reopen(path) { state ->
            val library = state.library
            assertTrue(state.saveCharacter(CharacterDraft(role), true))
            state.sendFirstMessage()
            assertTrue(state.saveBook(book("航线"), setOf(role.id), global = true))
            assertTrue(state.saveBook(book("地图")))
            assertTrue(state.savePersona(library.profiles.getValue("rain"), bookIds = listOf("航线")))
            state.updateChatBooks(ChatBooks(listOf("航线", "地图"), setOf("航线")))
            val item = library.items.single { it.id == "航线" }
            assertEquals(4, library.impact(item, state.chats).size)
            assertTrue(state.delete(item))
            assertEquals(listOf("地图"), state.current.hits())
        }
        reopen(path) { state ->
            val library = state.library
            assertNull(library.worldBooks["航线"])
            assertEquals(listOf("地图"), library.bookUses(state.current).map { it.id })
            assertTrue(state.delete(state.current.role.item, Role.Assistant.item))
            assertEquals(listOf("地图"), state.current.hits())
            assertTrue(state.deleteChat(state.current))
            assertTrue(library.chatBooks.isEmpty())
        }
        reopen(path) { state ->
            assertTrue(state.library.chatBooks.isEmpty())
            assertTrue("地图" in state.library.worldBooks)
        }
    }
}
