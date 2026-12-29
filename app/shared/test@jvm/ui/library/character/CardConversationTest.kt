package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.display.Paint
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.*

class CardConversationTest {
    @Test fun narrowPreviewRequiresExplicitSelection() {
        val requests = mutableListOf<Boolean>()
        val client = object : ChatClient by ChatCompletions {
            override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest): AgentReply {
                requests.add(request.native)
                val message = request.context.getValue("用户要求").jsonPrimitive.content
                when (message) {
                    "聊聊" -> return AgentReply(text = "他遇事冷静。")
                    "再想想" -> return AgentReply()
                    "等等" -> awaitCancellation()
                }
                return AgentReply(listOf(AgentCall(request.tool.name, buildJsonObject {
                    putJsonObject("changes") {
                        put("personality", "沉稳")
                        put("opening", if (message == "只改开场白") "请上船" else "再会".repeat(200))
                    }
                }, "test")))
            }
        }
        val state = AppState(false, client = client)
        val service = ChatService("s", "本地", "http://localhost", "")
        val model = ChatModel("m", "s", "m", 4096, 512)
        state.library.services[service.id] = service
        state.library.configs[model.id] = model
        state.library.models[0] = model.id
        val draft = CharacterDraft(Role("one", "渡船人", personality = "开朗", openings = listOf("你好")))
        for (dark in listOf(true, false)) {
            val owner = object : NavigationEventDispatcherOwner {
                override val navigationEventDispatcher = NavigationEventDispatcher()
            }
            var saved: CharacterDraft? = null
            val settings = AppearanceSettings(light = mapOf(Paint.Page to 0xfff5f5f1.toInt()))
            ImageComposeScene(320, 620) {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                    LuminaTheme(dark, settings) {
                        CardConversation(state, draft, true, {}) { dialogue, selected -> saved = dialogue.applyTo(draft, selected) }
                    }
                }
            }.use { scene ->
                var time = 0L
                fun settle() = repeat(18) { time += 16_666_667L; scene.render(time).close() }
                fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                fun find(label: String) = nodes().first {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
                fun click(label: String) {
                    assertTrue(find(label).config[SemanticsActions.OnClick].action!!())
                    settle()
                }
                fun input() = nodes().single { SemanticsActions.SetText in it.config }.config
                fun send(text: String) {
                    assertTrue(input()[SemanticsActions.SetText].action!!(AnnotatedString(text)))
                    settle()
                    requests.clear()
                    click("发送")
                }
                settle()
                send("改性格和开场白")
                assertNull(saved)
                assertTrue(SemanticsProperties.Disabled in find("应用").config)
                click("性格")
                click("开场白")
                send("聊聊")
                find("他遇事冷静。")
                assertEquals(ToggleableState.On, find("开场白").config[SemanticsProperties.ToggleableState])
                send("再想想")
                assertEquals(listOf(true, false), requests)
                find("重试")
                assertEquals("再想想", input()[SemanticsProperties.EditableText].text)
                send("等等")
                click("停止生成")
                assertEquals(listOf(true), requests)
                assertEquals("等等", input()[SemanticsProperties.EditableText].text)
                assertEquals(ToggleableState.On, find("开场白").config[SemanticsProperties.ToggleableState])
                send("只改开场白")
                assertEquals(ToggleableState.Off, find("开场白").config[SemanticsProperties.ToggleableState])
                assertEquals(ToggleableState.On, find("性格").config[SemanticsProperties.ToggleableState])
                assertFalse(SemanticsProperties.Disabled in find("应用").config)
                click("应用")
                assertEquals("沉稳", saved?.role?.personality)
                assertEquals("你好", saved?.role?.opening)
            }
        }
    }
}
