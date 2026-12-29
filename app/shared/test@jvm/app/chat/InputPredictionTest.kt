package io.github.kineks0_0.luminaweave.app.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.library.PredictionTiming
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.data.local.exchange.exportPreset
import io.github.kineks0_0.luminaweave.data.local.exchange.importPreset
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.ComposerPrediction
import io.github.kineks0_0.luminaweave.ui.chat.components.composer.MessageComposer
import kotlinx.coroutines.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class InputPredictionTest {
    private fun field(text: String) = TextFieldValue(text, TextRange(text.length))

    @Test fun composerWaitsForStartupBeforeReadingPreset() {
        val state = AppState(false)
        val chat = state.current
        val ready = mutableStateOf(false)
        val settings = lazy { PromptSettings() }
        chat.library.models[chat.id] = "chat"
        chat.library.settings[chat.preset.id] = settings
        ImageComposeScene(360, 180) {
            MessageComposer(chat, ready.value, false, state.viewModelScope, null, submit = state::submit)
        }.use { scene ->
            scene.render(0L).close()
            assertFalse(settings.isInitialized())
            ready.value = true
            scene.render(16_666_667L).close()
            assertTrue(settings.isInitialized())
        }
    }

    @Test fun spacesAndComposition() {
        val p = ComposerPrediction()
        p.suffix = "我们去海边吧"
        assertEquals(field("我们去海边吧"), p.edit(field(""), field(" ")))
        for ((prefix, suffix) in listOf("我想" to "去海边", "I" to " want")) {
            p.suffix = suffix
            val first = p.edit(field(prefix), field("$prefix "))
            assertEquals("$prefix ", first.text)
            assertEquals(field(prefix + suffix), p.edit(first, field("$prefix  ")))
        }
        p.suffix = " home"
        p.edit(field("Go"), field("Go "))
        assertEquals("Go home", p.edit(field("Go "), field("Go. ")).text)
        p.suffix = " home"
        assertEquals("Go. ", p.edit(field("Go"), field("Go. ")).text)
        p.suffix = "不采纳"
        assertEquals("wo ", p.edit(field("wo").copy(composition = TextRange(0, 2)), field("wo ")).text)
        assertEquals("  ", p.edit(field(" "), field("  ")).text)
    }

    @Test fun restoreOnlyOnePredictionWithoutOverwritingSharedText() {
        val defaults = PromptSettings()
        val shared = defaults.replyBlocks.last().entry!!
        val edited = defaults.editText(shared.copy(text = "只输出中文"))
        assertEquals("只输出中文", edited.suffixBlocks.last().text)
        val custom = edited.attach(PromptText("示例", "去海边"), PresetModule.Reply)
        val restored = custom.restorePrediction(PresetModule.Reply)
        assertEquals(defaults.replyBlocks.map { it.text }, restored.replyBlocks.map { it.text })
        assertEquals(edited.suffixBlocks, restored.suffixBlocks)
        assertEquals("去海边", restored.unusedTexts.single().text)
        assertNotEquals(shared.id, restored.replyBlocks.last().entry!!.id)
        val both = restored.restorePrediction(PresetModule.Suffix)
        assertEquals(restored.replyBlocks.last().entry, both.suffixBlocks.last().entry)
        assertTrue(both.unusedTexts.any { it.text == "只输出中文" })
    }

    @Test fun restoringDefaultsDoesNotLinkAnIdenticalChatPrompt() {
        val defaults = PromptSettings()
        val output = defaults.replyBlocks.last().entry!!
        val chat = PromptText(output.title, output.text)
        val settings = defaults.attach(chat, PresetModule.Chat).deleteText(output)
        val restored = settings.restorePrediction(PresetModule.Reply)
        assertEquals(output, restored.replyBlocks.last().entry)
        assertEquals(listOf(PresetModule.Chat), restored.uses(chat.id))
    }

    @Test fun emptyAndDisabledOrdersSurviveRestartAndExport() = withDatabase { path ->
        val defaults = PromptSettings()
        val settings = defaults.detach(defaults.replyBlocks.first().entry!!.id, PresetModule.Reply)
            .detach(defaults.replyBlocks.last().entry!!.id, PresetModule.Reply)
            .copy(suffixBlocks = defaults.suffixBlocks.reversed().map { it.copy(enabled = false, role = PromptRole.User) })
        reopen(path) { state -> state.updatePreset(state.current.preset, settings) }
        reopen(path) { state ->
            val saved = state.library.settingsFor(state.current.preset)
            assertEquals(settings, saved)
            val imported = importPreset(saved.exportPreset("预测")).defaults
            assertTrue(imported.replyBlocks.isEmpty())
            assertEquals(settings.suffixBlocks, imported.suffixBlocks)
            assertEquals(settings.unusedTexts, imported.unusedTexts)
        }
    }

    @Test fun predictionUsesCurrentOrderAndDoesNotReuseChangedInstructions() = withDatabase { path ->
        val requests = mutableListOf<List<PromptPart>>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit,
                effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
                requests.add(parts)
                onText("候选${requests.size}")
                return null
            }
        }
        reopen(path, client) { state ->
            val chat = state.current
            val model = ChatModel("chat", "service", "test", 16384, 512)
            state.configureModels(ChatService("service", "测试", "http://localhost", ""),
                listOf(model.item("聊天") to model), model.id)
            suspend fun predict(prefix: String = "") = chat.predict(prefix, state.viewModelScope, true)
            assertEquals("候选1", predict())
            assertEquals("候选1", predict())
            state.selectPreset(PromptPreset.Light)
            assertEquals("候选2", predict())
            val settings = state.library.settingsFor(chat.preset)
            val entry = settings.replyBlocks.last().entry!!
            val edited = settings.editText(entry.copy(text = "只输出中文"))
            state.updatePreset(chat.preset, edited)
            assertEquals("候选3", predict())
            assertEquals("只输出中文", requests.last()[1].text)
            state.updatePreset(chat.preset, edited.copy(replyBlocks = emptyList()))
            assertEquals("", predict())
            assertEquals("候选4", predict("今天"))
            assertEquals("只输出中文", requests.last()[1].text)
            assertTrue(requests.last().last().text.endsWith("用户草稿：今天"))

            state.updatePreset(chat.preset, edited)
            val caller = Thread.currentThread()
            val missingKey = lazy {
                assertNotSame(caller, Thread.currentThread())
                ""
            }
            state.library.services[model.serviceId] = ChatService(model.serviceId, "测试", "http://localhost",
                missingKey, requiresKey = true)
            assertEquals("", predict())
            assertTrue(missingKey.isInitialized())
            assertEquals(4, requests.size)
        }
    }

    @Test fun settingsSurviveRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.library.predictReply)
            assertTrue(state.library.sendCandidate)
            state.changeSendCandidate(false)
            assertFalse(state.library.predictSuffix)
            assertEquals(800, state.library.predictionDelay)
            assertEquals(PredictionTiming.Session, state.library.predictionTiming)
            state.changePredictionTiming(PredictionTiming.Active)
            state.predictReply(false)
            state.predictSuffix(true)
            state.predictionDelay(375)
            state.selectPredictionModel("custom")
        }
        reopen(path) { state ->
            assertEquals(PredictionTiming.Active, state.library.predictionTiming)
            assertFalse(state.library.predictReply)
            assertFalse(state.library.sendCandidate)
            assertTrue(state.library.predictSuffix)
            assertEquals(375, state.library.predictionDelay)
            assertEquals("custom", state.library.predictionModel)
        }
    }

    @Test fun continueAndAcceptHint() = withDatabase { path ->
        val calls = CopyOnWriteArrayList<String>()
        val firstPrediction = CompletableDeferred<Unit>()
        val client = object : ChatClient {
            override suspend fun models(service: ChatService) = emptyList<ListedModel>()
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit,
                effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
                calls.add(model.id)
                onSent()
                if (model.id != "predict") onText("想去哪？")
                else if (calls.size == 2) {
                    firstPrediction.await()
                    onText("海边吧")
                } else onText("换个话题")
                return null
            }
        }
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val model = ChatModel("chat", "service", "test", 16384, 512)
                val predict = model.copy(id = "predict", modelId = "predict")
                state.configureModels(ChatService("service", "测试", "http://localhost", ""),
                    listOf(model.item("聊天") to model, predict.item("预测") to predict), model.id)
                state.selectPredictionModel(predict.id)
                chat.draft = ""
                val original = chat.messages.toList()
                state.submit()
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertTrue(chat.lastRequest!!.parts.last { it.role == "user" }.text.startsWith("请继续当前对话"))
                assertEquals(original, chat.messages.dropLast(1))
                assertFalse(chat.messages.last().fromUser)
                assertEquals(original.last().id, chat.messages.last().parentId)
                val ready = mutableStateOf(false)
                ImageComposeScene(360, 180) {
                    MessageComposer(state.current, ready.value, false, state.viewModelScope, null, submit = state::submit)
                }.use { scene ->
                    var frame = 0L
                    suspend fun settle() = repeat(6) {
                        Snapshot.sendApplyNotifications()
                        scene.render(frame++ * 16_666_667L).close()
                        yield()
                    }
                    suspend fun awaitCalls(count: Int) {
                        settle()
                        withTimeout(5000) { while (calls.size < count) delay(1) }
                    }
                    settle()
                    assertEquals(listOf("chat"), calls)
                    ready.value = true
                    awaitCalls(2)
                    assertEquals(listOf("chat", "predict"), calls)
                    val other = state.chats.first { it.title == "花店的雨天" }
                    state.open(other)
                    other.draft = "先保留草稿"
                    settle()
                    assertEquals(2, calls.size)
                    other.draft = ""
                    settle()
                    assertEquals(2, calls.size)
                    state.open(chat)
                    settle()
                    state.open(other)
                    awaitCalls(3)
                    assertEquals(listOf("chat", "predict", "predict"), calls)
                    state.open(chat)
                    settle()
                    assertEquals(3, calls.size)
                    firstPrediction.complete(Unit)
                    settle()
                    state.changePredictionTiming(PredictionTiming.Reply)
                    chat.select(chat.branches.last())
                    settle()
                    assertEquals(3, calls.size)
                    chat.draft = "草稿"
                    state.changePredictionTiming(PredictionTiming.Active)
                    settle()
                    chat.draft = ""
                    awaitCalls(4)
                    assertEquals(4, calls.size)
                    chat.select(chat.branches.first())
                    settle()
                    assertEquals(4, calls.size)
                    assertEquals("", chat.draft)
                    suspend fun clickSend(label: String) {
                        val button = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                            .single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
                        assertTrue(button.config[SemanticsActions.OnClick].action!!())
                        withTimeout(5000) { while (chat.busy) delay(10) }
                        settle()
                    }
                    clickSend("发送候选")
                    assertEquals("海边吧", chat.messages.dropLast(1).last().text)
                    assertTrue(chat.messages.dropLast(1).last().fromUser)
                    assertEquals("", chat.draft)
                    val count = chat.messages.size
                    state.changeSendCandidate(false)
                    settle()
                    clickSend("继续")
                    assertEquals(count + 1, chat.messages.size)
                    assertFalse(chat.messages.last().fromUser)
                    val input = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                        .single { SemanticsActions.SetText in it.config }.config
                    assertTrue(input[SemanticsActions.SetText].action!!(AnnotatedString(" ")))
                    assertEquals("换个话题", chat.draft)
                }
            }
            reopen(path, client) { state ->
                assertEquals("想去哪？", state.current.messages.last().text)
                assertEquals("换个话题", state.current.draft)

                state.open(state.chats.first { it.title == "星轨观测" })
                val chat = state.current
                state.configureModel(state.library.items.first { it.id == "chat" })
                val expected = chat.buildPrompt(emptyList(), "")
                chat.regenerate(this, chat.messages.single())
                withTimeout(5000) { while (chat.busy) delay(10) }
                assertEquals(expected, chat.lastRequest!!.parts)
            }
        }
    }
}
