package io.github.kineks0_0.luminaweave.app.model

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.sendFirstMessage
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.BalanceRule
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.resources.*
import io.github.kineks0_0.luminaweave.ui.components.icon
import io.github.kineks0_0.luminaweave.ui.components.modelIcon
import io.github.kineks0_0.luminaweave.ui.components.serviceIcon
import io.github.kineks0_0.luminaweave.ui.settings.model.modelGroups
import kotlin.test.*

class ModelServicesTest {
    private val service = ChatService("service", "Example", "https://example.com/v1", "")
    private val chat = ChatModel("chat", service.id, "Flash", 8192, 512)
    private val summary = chat.copy(id = "summary", modelId = "Mini", maxOutput = 256)

    private fun AppState.add(model: ChatModel, displayName: String = "") =
        configureModel(model.item(displayName), service, model)

    @Test
    fun restoredServiceOnlyReadsCredentialWhenNeeded() {
        val credential = lazy { "secret" }
        val restored = ChatService(service.id, service.name, service.url, credential, requiresKey = true)
        assertEquals(service.endpoint, restored.endpoint)
        assertFalse(credential.isInitialized())
        assertFalse(restored.needsKey)
        assertEquals("secret", restored.key)
        assertTrue(ChatService(service.id, service.name, service.url, lazy { "" }, requiresKey = true).needsKey)
    }

    @Test
    fun tokenizerChoiceSurvivesReopen() = withDatabase { path ->
        val custom = chat.copy(tokenizer = "qwen3")
        reopen(path) { it.add(custom) }
        reopen(path) { assertEquals(custom, it.library.configs[custom.id]) }
    }

    @Test
    fun pickingChatModelUpdatesDefaultAndKeepsEarlierChats() = withDatabase { path ->
        reopen(path) { state ->
            state.sendFirstMessage()
            state.add(chat)
            state.add(summary)
            state.panel = Panel.Model
            state.configureModel(summary.item(""))
        }
        reopen(path) { state ->
            assertEquals(summary.id, state.library.defaultModel)
            assertEquals(summary, state.current.memory.chatModel)
            val previous = state.current
            state.start(previous.role)
            assertEquals(summary, state.current.memory.chatModel)
            state.panel = Panel.Model
            state.configureModel(chat.item(""))
            assertEquals(chat.id, state.library.defaultModel)
            assertEquals(chat, state.current.memory.chatModel)
            assertEquals(summary, previous.memory.chatModel)
        }
    }

    @Test
    fun displayNameSurvivesRestartAndCanBeClearedWithoutChangingModel() = withDatabase { path ->
        reopen(path) { state ->
            state.add(chat)
            state.selectSummaryModel(chat.id)
            state.tab = Tab.Settings
            state.add(chat, "  日常对话  ")
        }
        reopen(path) { state ->
            assertEquals("日常对话 · Example", state.modelName)
            assertEquals(chat, state.current.memory.model)
            for (term in listOf("日常", "flash")) {
                assertEquals(chat.id, state.library.modelGroups(term).single().models.single().id)
            }
            state.add(chat, "  ")
        }
        reopen(path) { state ->
            assertEquals("Flash · Example", state.modelName)
            assertEquals(chat.id, state.library.summaryModel)
            assertEquals(chat, state.current.memory.chatModel)
        }
    }

    @Test
    fun providerAndModelIconsStayIndependentOfConnectionSettings() {
        val gateway = ChatService("proxy", "代理", "https://openrouter.ai/api/v1", "")
        assertEquals(Res.drawable.brand_openrouter, gateway.icon)
        assertEquals(Res.drawable.brand_deepseek, modelIcon("deepseek-ai/DeepSeek-V3", gateway.icon))
        assertEquals(Res.drawable.brand_qwen, modelIcon("Qwen/Qwen3.5-32B:free", gateway.icon))
        assertEquals(Res.drawable.brand_claude, modelIcon("anthropic/claude-sonnet-4", gateway.icon))
        assertEquals(Res.drawable.brand_openai, modelIcon("gpt-4.1", gateway.icon))
        assertEquals(gateway.icon, modelIcon("private-model", gateway.icon))
        assertEquals(Res.drawable.brand_deepseek, serviceIcon("个人账户", "https://api.deepseek.com/v1"))
        assertEquals(Res.drawable.brand_openuncensored, ServicePreset.OpenUncensored.newService().icon)
        assertEquals(Res.drawable.brand_openuncensored, serviceIcon("备用", "https://openuncensored.com/api/v1"))
        assertEquals(Res.drawable.brand_typesafe, serviceIcon("备用", "https://api.typesafe.ai/v1"))
        assertEquals(Res.drawable.brand_jina, serviceIcon("备用", "https://api.jina.ai/v1"))
        assertEquals(Res.drawable.brand_typesafe, modelIcon("typesafe/jev-latest"))
        assertEquals(Res.drawable.brand_jina, modelIcon("jina-decision-v1"))
        assertEquals(ServicePreset.OpenRouter, gateway.preset)
    }

    @Test
    fun customServiceFallsBackToProtocolWithoutOverridingKnownModels() {
        val gateway = ChatService("proxy", "个人账户", "https://example.org/v1", "")
        assertEquals(Res.drawable.brand_openai, gateway.icon)
        assertEquals(Res.drawable.brand_openai, modelIcon("private-model", gateway.icon))
        assertEquals(Res.drawable.brand_deepseek, modelIcon("deepseek-chat", gateway.icon))
        assertEquals(Res.drawable.brand_qwen, serviceIcon("通义千问", gateway.url))
        assertEquals(Res.drawable.ic_hard_drive, AppState(false).library.modelIcon(demoModel.id))
        assertNull(gateway.preset)
    }

    @Test
    fun searchMatchesWholeServicesOrIndividualModels() {
        val state = AppState(false)
        assertTrue(state.library.modelGroups().isEmpty())
        state.add(chat)
        state.add(summary)
        state.configureModel()
        val library = state.library
        assertEquals(2, library.modelGroups().size)
        assertEquals(2, library.modelGroups(" EXAmple ").single().models.size)
        assertEquals(chat.id, library.modelGroups("flash").single().models.single().id)
        assertEquals(demoModel, library.modelGroups("本地").single().models.single())
        assertTrue(library.modelGroups("missing").isEmpty())
    }

    @Test
    fun outputFilterAppliesToServiceNamesAndModelSearch() {
        val state = AppState(false)
        state.add(chat.copy(modalities = Modalities(input = setOf(Modality.Text, Modality.Image))))
        state.add(summary.copy(modalities = Modalities(output = setOf(Modality.Image))))
        val library = state.library
        assertEquals(summary.id, library.modelGroups("Example", Modality.Image).single().models.single().id)
        assertEquals(chat.id, library.modelGroups("flash", Modality.Text).single().models.single().id)
        assertTrue(library.modelGroups("flash", Modality.Image).isEmpty())
        assertTrue(library.modelGroups(output = Modality.Decisions).isEmpty())
    }

    @Test
    fun emptyServiceSurvivesRestartUntilExplicitlyDeleted() = withDatabase { path ->
        reopen(path) { state ->
            state.add(chat)
            state.updateService(ChatService(service.id, service.name, service.url, "fixture"))
            assertFalse(state.deleteService(service.id))
            assertTrue(state.delete(state.library.items.single { it.id == chat.id }))
            assertTrue(state.library.modelGroups("example").single().models.isEmpty())
            assertTrue(state.library.modelGroups("flash").isEmpty())
        }
        reopen(path) { state ->
            val saved = assertNotNull(state.library.modelGroups().single().service)
            assertEquals("fixture", saved.key)
            assertEquals(service.url, saved.url)
            state.configureModel(summary.item(""), saved, summary)
            assertEquals(summary.id, state.library.modelGroups().single().models.single().id)
            assertTrue(state.delete(state.library.items.single { it.id == summary.id }))
            assertTrue(state.deleteService(saved.id))
            assertTrue(state.library.modelGroups().isEmpty())
        }
        reopen(path) { state -> assertTrue(state.library.services.isEmpty()) }
    }

    @Test
    fun memoryModelChoicesAreIndependentAndDeleteWithTheirModel() = withDatabase { path ->
        reopen(path) { state ->
            state.add(chat)
            state.tab = Tab.Settings
            state.openServices(service.id)
            state.add(summary)
            state.selectSummaryModel(summary.id)
            state.selectOrganizationModel(chat.id)
        }
        reopen(path) { state ->
            val library = state.library
            assertEquals(chat.id, library.organizationModel)
            assertEquals(summary, state.current.memory.model)
            state.selectSummaryModel(null)
            assertEquals(chat, state.current.memory.model)
            assertEquals(chat.id, library.organizationModel)
            state.selectOrganizationModel(null)
            assertNull(library.organizationModel)
            state.selectOrganizationModel(summary.id)
            val item = library.items.first { it.id == summary.id }
            assertEquals(listOf("记忆整理模型"), library.impact(item, state.chats))
            assertTrue(state.delete(item))
            assertNull(library.organizationModel)
        }
        reopen(path) { state ->
            assertNull(state.library.organizationModel)
            assertNull(state.library.summaryModel)
            assertEquals(chat.id, state.library.defaultModel)
        }
    }

    @Test
    fun migratingServicePreservesKeyAndSavesNewBalanceRule() = withDatabase { path ->
        val rule = BalanceRule(false, "/balance", "data.left", "data.total", "USD", "0.01")
        reopen(path) { state ->
            state.add(chat)
            state.updateService(ChatService(service.id, service.name, service.url, "fixture"))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE service DROP COLUMN balanceRule")
            db.execSQL("PRAGMA user_version = 27")
        }
        reopen(path) { state ->
            val saved = state.library.services.getValue(service.id)
            assertNull(saved.balanceRule)
            assertEquals("fixture", saved.key)
            val updated = ChatService(saved.id, saved.name, saved.url, saved.key, balanceRule = rule)
            state.configureModels(updated, listOf(chat.item("") to chat, summary.item("") to summary), chat.id)
        }
        reopen(path) { state ->
            val saved = state.library.services.getValue(service.id)
            assertEquals(rule, saved.balanceRule)
            assertEquals("fixture", saved.key)
            assertEquals(chat.id, state.library.defaultModel)
            assertEquals(summary, state.library.configs[summary.id])
        }
    }

    @Test
    fun existingServiceKeepsChatCompletionsUntilProtocolIsChanged() = withDatabase { path ->
        reopen(path) { state ->
            state.add(chat)
            state.current.draft = "保留会话"
            state.updateService(ChatService(service.id, service.name, service.url, "fixture"))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE request_part DROP COLUMN purpose")
            db.execSQL("ALTER TABLE service DROP COLUMN protocol")
            db.execSQL("PRAGMA user_version = 10")
        }
        reopen(path) { state ->
            val saved = state.library.services.getValue(service.id)
            assertEquals(ServiceProtocol.ChatCompletions, saved.protocol)
            assertEquals("fixture", saved.key)
            state.updateService(ChatService(saved.id, saved.name, saved.url, saved.key, protocol = ServiceProtocol.Responses))
        }
        reopen(path) { state ->
            val saved = state.library.services.getValue(service.id)
            assertEquals("${service.url}/responses", saved.endpoint)
            assertEquals("fixture", saved.key)
            assertEquals(chat, state.current.memory.chatModel)
            assertEquals(chat.id, state.library.defaultModel)
        }
    }

    @Test
    fun editingSharedConnectionPreservesModelParametersAndSelections() = withDatabase { path ->
        reopen(path) { state ->
            state.add(chat)
            state.tab = Tab.Settings
            state.openServices(service.id)
            state.add(summary)
            state.selectSummaryModel(summary.id)
            state.updateService(ChatService(service.id, "新连接", "https://example.org/v1", "fixture"))
        }
        reopen(path) { state ->
            val library = state.library
            assertEquals(chat.id, library.defaultModel)
            assertEquals(chat.id, library.models[state.current.id])
            assertEquals(summary.id, library.summaryModel)
            assertEquals(chat, library.configs[chat.id])
            assertEquals(summary, library.configs[summary.id])
            assertEquals("Flash · 新连接", library.modelLabel(chat.id))
            assertEquals("Mini · 新连接", library.modelLabel(summary.id))
            assertEquals("https://example.org/v1", library.services.getValue(service.id).url)
            assertEquals("fixture", library.services.getValue(service.id).key)
            assertTrue(state.delete(library.items.first { it.id == summary.id }))
            assertEquals(1, library.modelGroups().single().models.size)
            assertNull(library.summaryModel)
        }
    }
}
