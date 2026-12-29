package io.github.kineks0_0.luminaweave.app.storage

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.exchange.*
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenExtension
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ChatArchiveTest {
    private val sample = """
        2025-05-25 08:54:39
        [角色}-XX1-开场-角色]
        第一行

        第二行
        ============================
        2025-05-25 08:56:36
        [用户]
        消息内容
        ============================
    """.trimIndent()

    @Test
    fun furryBarPreservesParagraphsAndSkipsCardGreeting() {
        val archive = assertNotNull(readChatArchive(ChatFormat.FurryBar, ("\uFEFF" + sample.replace("\n", "\r\n")).encodeToByteArray()))
        val state = sampleState()
        val original = state.current
        state.importChat(Role.Lan, archive, "用户")
        assertTrue(original in state.chats)
        assertEquals(listOf(
            ChatMessage(1, 0, false, "第一行\n\n第二行", sentAt = "2025-05-25 08:54:39"),
            ChatMessage(2, 1, true, "消息内容", sentAt = "2025-05-25 08:56:36")
        ), state.current.messages.toList())
        assertEquals("2025-05-25 08:54:39\n[阿岚]\n第一行\n\n第二行\n\n2025-05-25 08:56:36\n[用户]\n消息内容",
            state.current.chatText())
    }

    @Test
    fun fullLabelsDetermineSenderRegardlessOfOrderOrPunctuation() {
        val text = sample.replace("[角色}-XX1-开场-角色]", "[白川-01]").replace("[用户]", "[小夜-雨天-初遇-小夜]")
        val archive = assertNotNull(readChatArchive(ChatFormat.FurryBar, "$text\n$text".encodeToByteArray()))
        assertEquals(listOf("白川-01", "小夜-雨天-初遇-小夜"), archive.senders)
        val messages = archive.importBranches("白川-01").single().messages
        assertEquals(listOf(true, false, true, false), messages.map { it.fromUser })
        assertFailsWith<IllegalArgumentException> { archive.importBranches(null) }
    }

    @Test
    fun singleLabelCanRepresentOnlyRoleMessages() {
        val text = sample.substringBefore("============================")
        val archive = assertNotNull(readChatArchive(ChatFormat.FurryBar, text.encodeToByteArray()))
        assertFalse(archive.importBranches("").single().messages.single().fromUser)
        assertTrue(archive.importBranches(archive.senders.single()).single().messages.single().fromUser)
    }

    @Test
    fun importedTimestampsSurviveRestartAndExport() = withDatabase { path ->
        reopen(path) { state ->
            state.importChat(Role.Lan, assertNotNull(readChatArchive(ChatFormat.FurryBar, sample.encodeToByteArray())), "用户")
        }
        reopen(path) { state ->
            val json = state.current.chatJson(false)
            val archive = assertNotNull(readChatArchive(ChatFormat.LuminaWeave, json.encodeToByteArray()))
            assertEquals(listOf("2025-05-25 08:54:39", "2025-05-25 08:56:36"),
                archive.branches.single().messages.map { it.sentAt })
        }
    }

    @Test
    fun rejectsFilesThatDoNotMatchSelectedFormat() = runBlocking {
        val json = sampleState().current.chatJson(false)
        assertNull(readChatArchive(ChatFormat.LuminaWeave, sample.encodeToByteArray()))
        assertNull(readChatArchive(ChatFormat.FurryBar, json.encodeToByteArray()))
    }

    @Test
    fun invalidFilesDoNotImportPartialHistory() {
        for (text in listOf("", "{}", "$sample\n无效记录", sample.replace("[用户]", "用户"))) {
            for (format in ChatFormat.entries) assertNull(readChatArchive(format, text.encodeToByteArray()))
        }
    }

    @Test
    fun nativeRoundTripRestoresSharedHistoryAndActiveBranchAfterRestart() = withDatabase { path ->
        reopen(path) { state ->
            val first = ChatMessage(1, 0, true, "你好", extensions = mapOf(DiagnosticsOwner to MessageExtension(0, "private")))
            val a = Branch(1, listOf(first, ChatMessage(2, 1, false, "A")))
            val b = Branch(2, listOf(first, ChatMessage(4, 1, false, "B", interrupted = true)))
            val chat = state.createChat(Role.Lan, "测试会话", "", listOf(a, b), 2)
            val json = chat.chatJson(false)
            assertFalse("private" in json)
            assertFalse(Role.Lan.bio in json)
            val archive = assertNotNull(readChatArchive(ChatFormat.LuminaWeave, json.encodeToByteArray()))
            assertEquals(3, archive.count)
            assertNull(archive.card)
            state.importChat(Role.Nan, archive)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals("测试会话", chat.title)
            assertEquals(Role.Nan.id, chat.role.id)
            assertEquals(2, chat.active.id)
            assertEquals(listOf("你好", "B"), chat.messages.map { it.text })
            assertTrue(chat.messages.last().interrupted)
            assertEquals("A", chat.branches.first().messages.last().text)
            assertEquals(chat.messages.first().id, chat.branches.first().messages.first().id)
        }
    }

    @Test
    fun hiddenSharedMessageStaysHiddenThroughEditRestartAndJson() = withDatabase { path ->
        reopen(path) { state ->
            val first = ChatMessage(1, 0, true, "原文", extensions = hiddenExtension(0) +
                (DiagnosticsOwner to MessageExtension(0, "旧分析")))
            val a = Branch(1, listOf(first, ChatMessage(2, 1, false, "东岸")))
            val b = Branch(2, listOf(first, ChatMessage(3, 1, false, "西岸")))
            state.importChat(Role.Lan, ChatArchive(ChatFormat.LuminaWeave, 3, listOf(a, b)))
            val chat = state.current
            assertTrue(chat.editMessage(first, "隐藏的灯塔"))
            assertNull(chat.messages.first().extension(DiagnosticsOwner))
            assertTrue(chat.branches.all { it.messages.first().hiddenFromPrompt })
            assertTrue(chat.preview.parts.none { "隐藏的灯塔" in it.text })
        }
        reopen(path) { state ->
            val chat = state.current
            assertTrue(chat.messages.first().hiddenFromPrompt)
            assertEquals("[阿岚]\n东岸", chat.chatText())
            assertEquals("[用户]\n隐藏的灯塔\n\n[阿岚]\n东岸", chat.chatText(includeHidden = true))
            val json = chat.chatJson(false)
            assertFalse("旧分析" in json)
            val archive = assertNotNull(readChatArchive(ChatFormat.LuminaWeave, json.encodeToByteArray()))
            state.importChat(Role.Lan, archive)
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(2, chat.branches.size)
            for (branch in chat.branches) {
                chat.select(branch)
                assertEquals("隐藏的灯塔", chat.messages.first().text)
                assertTrue(chat.messages.first().hiddenFromPrompt)
                assertTrue(chat.preview.parts.none { "隐藏的灯塔" in it.text })
            }
        }
    }

    @Test
    fun embeddedCardGetsNewIdentityAndPreservesAvatar() = runBlocking {
        val avatar = byteArrayOf(1, 2, 3)
        val role = Role.Lan.copy(avatar = LibraryImage.Bytes(avatar), openings = listOf("一", "二"), openingIds = listOf(0, 1), defaultOpening = 1)
        val state = sampleState()
        state.start(role)
        val json = state.current.chatJson(true)
        val archive = assertNotNull(readChatArchive(ChatFormat.LuminaWeave, json.encodeToByteArray()))
        val card = assertNotNull(archive.card)
        assertNotEquals(role.id, card.id)
        assertEquals(role.bio, card.bio)
        assertEquals("二", card.opening)
        assertContentEquals(avatar, card.avatar?.read())
        assertTrue(state.saveCharacter(CharacterDraft(card.copy(title = "新角色")), false))
        assertNull(readChatArchive(ChatFormat.LuminaWeave, json.replace("\"parent\":0", "\"parent\":1").encodeToByteArray()))
    }
}
