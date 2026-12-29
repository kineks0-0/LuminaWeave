package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.Lan
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.exchange.ChatFormat
import io.github.kineks0_0.luminaweave.data.local.exchange.readChatArchive
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.BranchTree
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernRow
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import java.io.ByteArrayOutputStream
import kotlin.test.*
import kotlinx.serialization.json.*

class TavernChatTest {
    private val story = """
        {"user_name":"unused","character_name":"unused","chat_metadata":{"note":"旧设置"}}
        {"is_user":false,"is_system":true,"mes":"幕后记录"}
        {"is_user":true,"mes":"去哪？","send_date":"原始时间"}
        {"name":"阿岚","is_user":false,"mes":"去码头","swipes":["去钟楼","码头","回旅馆"],"swipe_id":1,"swipe_info":[{"send_date":100},{"send_date":200},null]}
        {"is_user":true,"mes":"登船"}
        {"is_user":false,"mes":"进入船舱","swipes":["留在甲板","进入船舱"],"swipe_id":1}
    """.trimIndent()

    private fun read(input: String) = assertNotNull(readChatArchive(ChatFormat.SillyTavern, input.encodeToByteArray()))

    @Test
    fun onlySelectedRepliesLeadToLaterChoices() {
        val archive = read("\uFEFF" + story.replace("\n", "\r\n"))
        assertEquals("阿岚", archive.roleName)
        assertEquals(8, archive.count)
        assertEquals(1, archive.hiddenCount)
        assertEquals(setOf("会话扩展设置"), archive.omitted)
        val (main, tower, inn, deck) = archive.branches
        assertEquals(4, archive.branchCount)
        assertEquals(main.id, archive.active)
        assertEquals(listOf("幕后记录", "去哪？", "去码头", "登船", "进入船舱"), main.messages.map { it.text })
        assertEquals(listOf("去钟楼", "回旅馆", "留在甲板"), listOf(tower, inn, deck).map { it.messages.last().text })
        assertEquals(3, tower.messages.size)
        assertEquals("100", tower.messages.last().sentAt)
        assertEquals("原始时间", main.messages[1].sentAt)
        assertEquals("200", main.messages[2].sentAt)
        assertSame(main.messages[1], inn.messages[1])
        assertSame(main.messages[3], deck.messages[3])
        assertTrue(archive.branches.all { it.messages.first().hiddenFromPrompt })
    }

    @Test
    fun headerlessAndIdenticalRepliesKeepTheirOwnIds() {
        val archive = read("""{"is_user":false,"mes":"晚安","swipes":["晚安","晚安"],"swipe_id":1}""")
        assertEquals(2, archive.branchCount)
        assertEquals(2, archive.branches.map { it.messages.single().id }.distinct().size)
    }

    @Test
    fun previewIncludesAttachmentsAndExtraDataFoundOnlyOnAlternatives() {
        val archive = read("""{"is_user":false,"mes":"B","swipes":["A","B"],"swipe_id":1,"swipe_info":[{"send_date":"昨日","extra":{"image":"a.jpg"}},{"extra":{}}]}""")
        assertEquals(setOf("附件", "消息扩展数据"), archive.omitted)
        assertEquals("B", archive.branches.first().messages.single().text)
        assertEquals("昨日", archive.branches.last().messages.single().sentAt)
    }

    @Test
    fun manyRoundsKeepOnlyTheSharedHistoryBeforeEachAlternative() = withDatabase { path ->
        val archive = read(buildString {
            for (i in 1..150) {
                appendLine("""{"is_user":true,"mes":"问题$i"}""")
                appendLine("""{"is_user":false,"mes":"B$i","swipes":["A$i","B$i","C$i"],"swipe_id":1}""")
            }
        })
        assertEquals(301, archive.branchCount)
        reopen(path) { it.importChat(Role.Lan, archive) }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(600, chat.tree.messages.count())
            assertEquals(300, chat.messages.size)
            assertEquals("B150", chat.messages.last().text)
            assertEquals(2, chat.branches[1].messages.size)
            assertEquals("C150", chat.branches.last().messages.last().text)
            assertSame(chat.messages[298], chat.branches.last().messages[298])
            val current = chat.messages.last().id
            val rows = chat.tree.rows(current)
            val folds = rows.map { it.entry }.filterIsInstance<BranchTree.Fold>()
            assertEquals(150, folds.size)
            assertTrue(folds.all { it.branches && it.count == 1 })
            assertTrue(rows.any { it.entry is BranchTree.Message && it.entry.node.message.id == current })
            val all = chat.tree.rows(current, folds.map { it.key }.toSet())
            val entries = all.map { it.entry }.filterIsInstance<BranchTree.Message>()
            assertEquals(600, entries.size)
            assertEquals(600, entries.distinctBy { it.node.message.id }.size)
            assertEquals(chat.branches.toSet(), entries.map { it.target }.toSet())
            assertEquals(1, all.maxOf { it.depth })
        }
    }

    @Test
    fun invalidRowReportsOriginalLineAndRejectsWholeArchive() {
        for (bad in listOf(
            "{", "[]", """{"is_user":true}""", """{"mes":"a","is_user":false,"swipes":["a"],"swipe_id":4}""",
            """{"mes":"a","is_user":1}""",
            """{"mes":"a","is_user":false,"is_system":null}""",
            """{"mes":"a","is_user":false,"is_hidden":"no"}""",
            """{"mes":"a","is_user":false,"is_system":true,"is_hidden":[]}"""
        )) {
            var error = ""
            assertNull(readChatArchive(ChatFormat.SillyTavern, "\n$story\n\n$bad".encodeToByteArray()) { error = it })
            assertContains(error, "第 9 行")
        }
        assertNull(readChatArchive(ChatFormat.SillyTavern, """{"chat_metadata":{}}""".encodeToByteArray()))
        val group = """{"is_user":false,"mes":"出发","original_avatar":"A.png","extra":{"gen_id":1}}"""
        assertNull(readChatArchive(ChatFormat.SillyTavern, group.encodeToByteArray()))
    }

    @Test
    fun restartAndZipKeepTheActivePathAndAllowContinuingAnotherReply() = withDatabase { path ->
        val out = ByteArrayOutputStream()
        var sourceId = 0
        reopen(path) { state -> state.importChat(Role.Lan, read(story)) }
        reopen(path) { state ->
            val chat = state.current
            sourceId = chat.id
            assertEquals("进入船舱", chat.messages.last().text)
            assertTrue(chat.preview.parts.none { "幕后记录" in it.text || "留在甲板" in it.text })
            val selection = mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title),
                BackupGroup.Characters to mapOf(chat.role.id to chat.role.title))
            assertTrue(state.exportData(selection, out, singleChat = true))
            val backup = DataBackup { out.toByteArray().inputStream() }
            assertTrue(state.importData(backup, backup.options - BackupGroup.Characters, singleChat = true))
        }
        reopen(path) { state ->
            val chat = state.current
            assertNotEquals(sourceId, chat.id)
            assertEquals(4, chat.branches.size)
            assertEquals("进入船舱", chat.messages.last().text)
            val tower = chat.branches.single { it.messages.last().text == "去钟楼" }
            assertSame(chat.messages[1], tower.messages[1])
            assertTrue(tower.messages.first().hiddenFromPrompt)
            chat.select(tower)
            val next = TavernRow(null, buildJsonObject { put("role", "user"); put("text", "敲钟") })
            assertTrue(chat.saveCardRows(chat.messages.size, listOf(next)) { _, _ -> null })
        }
        reopen(path) { state ->
            val chat = state.current
            assertEquals(listOf("去钟楼", "敲钟"), chat.messages.takeLast(2).map { it.text })
            assertEquals("进入船舱", chat.branches.first().messages.last().text)
            assertEquals(9, chat.tree.messages.count())
        }
    }
}
