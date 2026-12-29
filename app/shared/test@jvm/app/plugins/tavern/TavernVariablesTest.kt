package io.github.kineks0_0.luminaweave.app.plugins.tavern

import androidx.compose.runtime.snapshots.Snapshot
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.data.local.exchange.importPreset
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernStory
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.needsStoryForDisplay
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.tavernPageOwner
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withVariableCommands
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.*
import kotlin.test.*

class TavernVariablesTest {
    @Test
    fun displayUsesOnlyReadsAndRecordedCommands() {
        val user = ChatMessage(2, 1, true, "{{GETGLOBALVAR::地点}}")
        assertTrue(user.needsStoryForDisplay())
        assertTrue(user.copy(text = "{{varexists::地点}}").needsStoryForDisplay())
        assertFalse(user.copy(text = "{{setvar::地点::山顶}}").needsStoryForDisplay())
        assertTrue(user.copy(text = "{{setvar::地点::山顶}}{{getvar::地点}}").needsStoryForDisplay())
        assertFalse(user.copy(text = "普通消息").needsStoryForDisplay())
        val reply = ChatMessage(3, 2, false, "{{setvar::地点::山顶}}")
        assertFalse(reply.needsStoryForDisplay())
        assertTrue(reply.copy(parentId = 0).needsStoryForDisplay())
        val recorded = reply.withVariableCommands()
        assertTrue(recorded.needsStoryForDisplay())
        assertFalse(recorded.copy(contentRevision = 1).needsStoryForDisplay())
        assertFalse(recorded.copy(interrupted = true).needsStoryForDisplay())
    }

    @Test
    fun branchStateSurvivesEditsAndRestartWithoutCountingPreviews() = withDatabase { path ->
        var reply = "爬坡。{{addvar::体力::-2}}还剩{{getvar::体力}}。"
        val calls = mutableListOf<List<PromptPart>>()
        val compressions = mutableListOf<List<PromptPart>>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                onSent()
                if (parts.any { it.source == "压缩指令" }) {
                    compressions.add(parts)
                    onText("山路行程")
                } else if (parts.any { it.purpose == PromptPurpose.Turn }) {
                    calls.add(parts)
                    reply.chunked(3).forEach(onText)
                } else onText("山路行程")
                return null
            }
        }
        val card = readCharacterCard("""{"name":"向导","description":"体力值 {{getvar::体力}}",
            "first_mes":"{{setvar::体力::10}}出发。","alternate_greetings":["{{setvar::体力::3}}返程。"]}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.plugins.enableTavern(false)
                assertTrue(state.saveCharacter(card, true))
                val chat = state.current
                chat.rename("山路")
                assertTrue(chat.storyVariables.isEmpty())
                state.plugins.enableTavern(true)
                val model = ChatModel("test", "service", "test-model", 4096, 512)
                state.configureModel(model.item(""), ChatService(model.serviceId, "测试", "http://localhost", ""), model)
                val preset = importPreset("""{"main_prompt":"{{decvar::体力}}点","name":"消耗"}""")
                state.selectPreset(state.addPreset(preset.title, preset.defaults.copy(historyLimit = 2)))
                val session = TavernSession(state)
                val start = chat.messages.first()
                assertTrue(session.apply(start, """{"draft":"上山","chat":{"行装":"水壶"}}"""))
                assertEquals("上山", chat.draft)
                repeat(3) {
                    assertTrue(chat.promptPlan().compose(debug = true).parts.any { it.text == "9点" })
                    assertEquals("10", chat.storyVariables["体力"])
                }
                val preview = chat.preview.parts
                chat.send(this)
                withTimeout(5000) { while (chat.busy) delay(10) }
                chat.active.backgroundCheck?.join()
                chat.active.compression?.result?.await()
                assertEquals(preview, calls.single())
                val compression = compressions.single()
                assertEquals("压缩指令", compression.last().source)
                assertEquals(preview.filterNot { it.purpose == PromptPurpose.Format }, compression.dropLast(1))
                assertEquals("山路行程", chat.summary?.text)
                val first = chat.active
                val message = chat.messages.last()
                assertEquals(reply, message.text)
                assertEquals("爬坡。还剩8。", chat.displayText(message, 0))
                assertEquals("8", chat.storyVariables["体力"])
                assertTrue(chat.buildPrompt(input = "继续").any { "体力值 8" in it.text })
                reply = "避开山路。"
                chat.regenerate(this, message)
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertEquals(preview.map { it.role to it.text }, calls.last().map { it.role to it.text })
                assertEquals("10", chat.storyVariables["体力"])
                assertEquals("水壶", chat.storyVariables["行装"])
                assertNull(session.snapshot)
                assertFalse(session.apply(start, """{"draft":"旧分支"}"""))
                assertEquals("", chat.draft)
                val second = chat.active
                chat.select(first, first.messages.first().id)
                assertEquals("10", chat.storyVariables["体力"])
                TavernSession(state).apply(start, """{"chat":{"行装":"背包"}}""")
                assertEquals("背包", chat.storyVariables["行装"])
                chat.select(second)
                assertEquals("水壶", chat.storyVariables["行装"])
                chat.select(first, start.id)
                assertTrue(chat.editMessage(chat.messages.first(), "{{setvar::体力::7}}出发。"))
                chat.select(first)
                assertEquals("5", chat.storyVariables["体力"])
                assertEquals("爬坡。还剩5。", chat.displayText(message, 0))
                assertNull(chat.storyVariables["行装"])
                chat.select(second)
                assertEquals("7", chat.storyVariables["体力"])
                chat.select(first)
            }
            reopen(path, client) { state ->
                val chat = state.current
                assertEquals("5", chat.storyVariables["体力"])
                chat.select(chat.branches.last())
                assertEquals("7", chat.storyVariables["体力"])
                chat.selectOpening(chat.openings.last())
                assertEquals("3", chat.storyVariables["体力"])
                state.plugins.enableTavern(false)
                assertTrue(chat.storyVariables.isEmpty())
                assertEquals(chat.messages.first().text, chat.displayText(chat.messages.first(), 0))
            }
        }
    }

    @Test
    fun replayReusesOnlyUnchangedFloorData() {
        fun page(n: Int) = MessageExtension(0, """{"messages":{"1:0":{"n":$n}}}""")
        val east = tavernPageOwner(1)
        val west = tavernPageOwner(2)
        val first = ChatMessage(1, 0, false, "码头", extensions = mapOf(east to page(1), west to page(2)))
        val original = TavernStory(listOf(first), 1).data(first)
        val path = listOf(first, ChatMessage(2, 1, true, "出发"))
        assertSame(original, TavernStory(path, 1).data(first))
        assertEquals("""{"n":2}""", TavernStory(path, 2).data(first).toString())
        val changed = first.copy(first.extensions + (east to page(3)))
        assertEquals("""{"n":3}""", TavernStory(listOf(changed), 1).data(changed).toString())
        val edited = first.copy(contentRevision = 1)
        assertEquals("{}", TavernStory(listOf(edited), 1).data(edited).toString())
    }

    @Test
    fun storyObservesCompletedRowsOnlyWhileStreaming() {
        val chat = AppState(false).current
        val branch = chat.active
        val greeting = ChatMessage(1, 0, false, "{{setvar::n::2}}")
        val user = ChatMessage(2, 1, true, "{{getvar::n}}")
        branch.messages.addAll(listOf(greeting, user))
        val path = chat.storyPath
        val first = ChatMessage(3, 2, false, "回复", interrupted = true)
        branch.startReply(first)
        val story = assertNotNull(chat.story)
        branch.messages[2] = first.copy(text = "回复{{incvar::n}}")
        var reads = 0
        Snapshot.observe(readObserver = { if (it === branch.messages) reads++ }) {
            assertSame(path, chat.storyPath)
            assertSame(story, chat.memory.history(path = chat.transcriptPath).context.input.story)
        }
        assertEquals(0, reads)
        assertEquals("2", chat.storyVariables["n"])

        branch.replaceMessage(0, greeting.copy(text = "{{setvar::n::4}}"))
        assertEquals("4", chat.displayText(user, 1))
        branch.messages[2] = branch.messages.last().copy(interrupted = false).withVariableCommands()
        branch.endReply()
        assertEquals("5", chat.storyVariables["n"])
        assertSame(branch.messages.last(), chat.storyPath.last())

        branch.startReply(ChatMessage(4, 3, false, "中断", interrupted = true))
        branch.endReply()
        assertEquals(3, chat.storyPath.size)
        assertEquals("中断", chat.transcriptPath.last().text)
        chat.select(branch, 1)
        assertEquals(listOf(1), chat.storyPath.map { it.id })
        assertEquals("4", chat.storyVariables["n"])
    }

    @Test
    fun onlyFinishedAssistantMessagesChangeState() {
        val greeting = ChatMessage(1, 0, false, "{{setvar::n::2}}{{setvar::路::东}}")
        val user = ChatMessage(2, 1, true, "{{incvar::n}}{{getvar::n}}")
        val answer = ChatMessage(3, 2, false, "{{incvar::n}} {{addvar::路::岸}}{{getvar::路}}{{deletevar::路}}{{hasvar::路}}")
        val partial = answer.copy(interrupted = true).withVariableCommands()
        val pending = TavernStory(listOf(greeting, user, partial))
        assertEquals("2", pending.values["n"])
        assertEquals("{{incvar::n}}2", pending.text(user))
        val story = TavernStory(listOf(greeting, user, answer.withVariableCommands()))
        assertEquals("3 东岸false", story.text(answer))
        assertEquals(mapOf("n" to "3"), story.values)
    }
}
