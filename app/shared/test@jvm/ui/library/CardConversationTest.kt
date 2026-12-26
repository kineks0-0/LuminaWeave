package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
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
import kotlinx.serialization.json.*

class CardConversationTest {
    @Test fun narrowPreviewRequiresExplicitSelection() {
        val client = object : ChatClient by ChatCompletions {
            override suspend fun agent(service: ChatService, model: ChatModel, request: AgentRequest) =
                listOf(AgentCall(request.tool.name, buildJsonObject {
                    putJsonObject("changes") {
                        put("personality", "沉稳")
                        put("opening", "再会".repeat(200))
                    }
                }, "test"))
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
                    find(label).config[SemanticsActions.OnClick].action!!()
                    settle()
                }
                settle()
                nodes().single { SemanticsActions.SetText in it.config }.config[SemanticsActions.SetText]
                    .action!!(AnnotatedString("改性格和开场白"))
                settle()
                click("发送")
                assertNull(saved)
                assertTrue(SemanticsProperties.Disabled in find("应用").config)
                click("性格")
                assertFalse(SemanticsProperties.Disabled in find("应用").config)
                click("应用")
                assertEquals("沉稳", saved?.role?.personality)
                assertEquals("你好", saved?.role?.opening)
            }
        }
    }
}
