package io.github.kineks0_0.luminaweave.app.model

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.reasoning
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import kotlinx.coroutines.*
import kotlin.test.*

class ThinkingTest {
    private val service = ChatService("test", "本地", "http://localhost", "")
    private val levels = listOf(Effort.None, Effort.Auto, Effort.Low, Effort.High)
    private val a = ChatModel("a", service.id, "a", 8192, 512, Thinking(manual = levels))
    private val b = a.copy(id = "b", modelId = "b", thinking = Thinking(EffortSupport.DeepSeek, chat = Effort.Low))

    @Test
    fun requestTimeUnitSurvivesRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertFalse(state.library.requestTimeInMs)
            state.changeRequestTimeInMs(true)
        }
        reopen(path) { state -> assertTrue(state.library.requestTimeInMs) }
    }

    @Test
    fun rawRequestsExpireAcrossChats() {
        val log = RequestLog()
        val trace = RequestTrace("{}", "request", "response")
        for (chat in 1..101) log[chat, 1] = trace
        assertNull(log[1, 1])
        assertEquals(trace, log[2, 1])
        log.removeChat(2)
        assertNull(log[2, 1])
        assertEquals(trace, log[101, 1])
    }

    @Test
    fun modelSwitchSurvivesRestartAndPreservesEfforts() = withDatabase { path ->
        val preset = ServicePreset.DeepSeek
        val known = preset.models.first()
        val off = known.initialThinking().copy(enabled = false, compression = Effort.Low, organization = Effort.High)
        val custom = ListedModel("relay", reasoning = true).initialThinking()
        assertTrue(custom.enabled)
        assertNull(custom.chatEffort)
        assertFalse(ListedModel("unknown").initialThinking().enabled)
        reopen(path) { state ->
            val official = preset.newService()
            val model = b.copy(serviceId = official.id, modelId = known.id, thinking = off)
            state.configureModel(model.item(""), official, model)
            state.configureModel(a.item(""), service, a.copy(thinking = custom))
        }
        reopen(path) { state ->
            val saved = state.library.configs.getValue(b.id).thinking
            assertEquals(off, saved)
            assertTrue(saved.levels.isEmpty())
            assertNull(saved.chatEffort)
            assertNull(saved.compressionEffort)
            assertNull(saved.organizationEffort)
            assertEquals(Effort.High, saved.copy(enabled = true).chatEffort)
            assertEquals(custom, state.library.configs.getValue(a.id).thinking)
        }
    }

    @Test
    fun existingEffortsEnableReasoningOnUpgrade() = withDatabase { path ->
        reopen(path) { state ->
            state.configureModel(a.item(""), service, a)
            state.configureModel(b.item(""), service, b.copy(thinking = Thinking()))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE chat DROP COLUMN status")
            db.execSQL("ALTER TABLE model_config DROP COLUMN tokenizer")
            db.execSQL("ALTER TABLE message DROP COLUMN sentAt")
            db.execSQL("ALTER TABLE model_thinking DROP COLUMN enabled")
            db.execSQL("PRAGMA user_version = 15")
        }
        reopen(path) { state ->
            assertEquals(a.thinking, state.library.configs.getValue(a.id).thinking)
            assertFalse(state.library.configs.getValue(b.id).thinking.enabled)
        }
    }

    @Test
    fun eachPurposeFollowsItsOwnModelAndKeepsOverrides() = withDatabase { path ->
        reopen(path) { state ->
            state.configureModel(b.item(""), service, b)
            state.configureModel(a.item(""), service, a)
            state.selectSummaryModel(b.id)
            state.selectOrganizationModel(b.id)
            assertEquals(Effort.Auto, state.current.memory.chatModel?.thinking?.chatEffort)
            state.setChatEffort(a.id, Effort.High)
            val compression = state.current.memory.model!!.thinking
            assertEquals(Effort.Low, compression.compressionEffort)
            assertEquals(Effort.Low, compression.organizationEffort)
            val overrides = compression.copy(compression = Effort.High, title = Effort.Max)
            state.configureModel(b.item(""), service, b.copy(thinking = overrides))
            state.setChatEffort(b.id, Effort.None)
        }
        reopen(path) { state ->
            val saved = state.library.configs.getValue(b.id).thinking
            assertEquals(Effort.High, saved.compressionEffort)
            assertEquals(Effort.None, saved.organizationEffort)
            assertEquals(Effort.Max, saved.title)
            assertEquals(Effort.None, saved.copy(compression = null).compressionEffort)
            val manual = state.library.configs.getValue(a.id).thinking
            assertEquals(Effort.High, manual.chatEffort)
            assertEquals(levels, manual.manual)
            assertEquals(Effort.Auto, manual.withLevels(null, levels - Effort.High).chatEffort)
            assertNull(manual.withLevels(null, listOf(Effort.Low)).chatEffort)
        }
    }

    @Test
    fun onlyReplyTextEntersHistoryCompressionAndTitle() = withDatabase { path ->
        val efforts = mutableListOf<Effort?>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(
                service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
                onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?
            ): Int? {
                efforts.add(effort)
                assertFalse(parts.any { "推理片段" in it.text })
                onSent()
                onReasoning?.invoke("推理片段\n")
                if (parts.lastOrNull { it.role == "user" }?.text == "停止") awaitCancellation()
                onReasoning?.invoke("第二段")
                onText("正文")
                return null
            }
        }
        reopen(path, client) { state ->
            state.start(Role.Assistant)
            state.configureModel(b.item(""), service, b)
            state.selectSummaryModel(b.id)
            state.configureModel(a.item(""), service, a)
            val chat = state.current
            chat.draft = "停止"
            chat.send(this)
            withTimeout(3000) { while (chat.pendingReasoning.isEmpty()) delay(5) }
            chat.stop()
            assertTrue(chat.pendingReasoning.isEmpty())
            assertTrue(chat.messages.last().fromUser)
            chat.draft = "继续"
            chat.send(this)
            withTimeout(3000) { while (chat.busy || chat.title != "正文") delay(5) }
            assertEquals("推理片段\n第二段", chat.messages.last().reasoning()?.text)
            chat.compress(this, 0)
            chat.active.backgroundCheck?.join()
            chat.active.compression?.result?.await()
            assertEquals(listOf<Effort?>(Effort.Auto, Effort.Auto, Effort.None, Effort.Low), efforts)
        }
        reopen(path, client) { state ->
            val message = state.current.messages.last()
            assertEquals("正文", message.text)
            assertEquals("推理片段\n第二段", message.reasoning()?.text)
            assertEquals("正文", state.current.summary?.text)
        }
    }
}
