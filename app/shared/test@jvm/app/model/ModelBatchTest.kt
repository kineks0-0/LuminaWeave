package io.github.kineks0_0.luminaweave.app.model

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.model.saveCatalog
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.data.remote.bundledCatalog
import io.github.kineks0_0.luminaweave.data.remote.compactCatalog
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.ui.settings.model.ModelSources
import io.github.kineks0_0.luminaweave.ui.settings.model.modelGroups
import io.github.kineks0_0.luminaweave.ui.settings.model.save
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.*

class ModelBatchTest {
    private val service = ChatService("example", "Example", "https://example.com/v1", "")
    private val listed = listOf(ListedModel("A", 128000, outputLimit = 16384),
        ListedModel("B", 256000, EffortSupport.DeepSeek, 180000, 64000)).associateBy { it.id }
    private val options = ModelOptions(null, emptyMap(), listed)

    @Test
    fun modelListsReuseRequestsAndScrollOnlyWithinTheSameServicePage() = runBlocking {
        var calls = 0
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = listOf(ListedModel("model-${++calls}"))
        })
        val catalog = ModelCatalog("example\tA\t128000\t\t\t")
        val page = ModelSources(state, this)
        val source = page.get(service, catalog)
        source.load()
        source.load()
        yield()
        source.batchList.query = "model"
        source.batchList.scroll.requestScrollToItem(5, 12)
        val reopened = page.get(ChatService(service.id, service.name, service.url, ""), catalog)
        reopened.load()
        yield()
        assertEquals(1, calls)
        assertEquals(listOf("model-1"), reopened.options.available.toList())
        assertEquals("model", reopened.batchList.query)
        assertEquals(5, reopened.batchList.scroll.firstVisibleItemIndex)
        assertEquals(12, reopened.batchList.scroll.firstVisibleItemScrollOffset)
        assertEquals(0, reopened.singleList.scroll.firstVisibleItemIndex)
        reopened.load(refresh = true)
        yield()
        assertEquals(listOf("model-2"), source.options.available.toList())
        assertNotSame(source, page.get(ChatService("other", service.name, service.url, ""), catalog))
        assertNotSame(source, page.get(ChatService(service.id, service.name, service.url, "new"), catalog))
        assertNotSame(source, ModelSources(state, this).get(service, catalog))
    }

    @Test
    fun automaticNamesSurviveRestartAndPreserveServiceIds() = withDatabase { path ->
        val ids = listOf("gemini-2.5-flash", "Qwen/Qwen3-32B", "openai/GPT-4o-mini")
        val names = listOf("Gemini 2.5 Flash", "Qwen/Qwen3 32B", "Openai/GPT 4o Mini")
        val batch = ModelBatch(service.id)
        batch.applySelection(ids, emptySet(), options)
        assertEquals(names, batch.rows.map { it.title })
        reopen(path) { batch.save(it, service) }
        reopen(path) { state ->
            val library = state.library
            for ((index, row) in batch.rows.withIndex()) {
                assertEquals(ids[index], library.configs.getValue(row.model.id).modelId)
                assertEquals(names[index], library.name(row.model.id))
            }
            assertEquals("Gemini 2.5 Flash · Example", state.modelName)
            for (term in listOf("gemini-2.5", "gemini 2.5")) {
                assertEquals(batch.rows.first().model.id, library.modelGroups(term).single().models.single().id)
            }
        }
    }

    @Test
    fun mergeAndEditPreservesOrderSelectionAndExplicitOutput() {
        val batch = ModelBatch(service.id)
        batch.applySelection(listOf("A", "B", " B ", "C", "added", ""), setOf("added"), options)
        val (a, b, c) = batch.rows
        assertEquals(listOf("A", "B", "C"), batch.rows.map { it.model.modelId })
        assertEquals(listOf(16384, 32000, 2048), batch.rows.map { it.model.maxOutput })
        assertTrue(c.model.estimated)
        assertEquals(a.model.id, batch.selected)
        batch.select(b)
        val edited = b.copy(model = b.model.copy(maxOutput = 48000), displayName = "长文", edited = true)
        batch.replace(edited)
        batch.applySelection(listOf("B", "C", "D"), emptySet(), options)
        assertEquals(edited, batch.rows.first())
        assertEquals(edited.model.id, batch.selected)
        batch.remove(edited)
        assertEquals(c.model.id, batch.selected)
    }

    @Test
    fun firstChoiceAndModelLimitsPersistWithoutSendingOrOverwritingDefault() = withDatabase { path ->
        val batch = ModelBatch(service.id)
        batch.applySelection(listOf("A", "B", "C"), emptySet(), options)
        val (a, b, c) = batch.rows
        batch.select(b)
        reopen(path) { state ->
            state.current.draft = "草稿"
            batch.save(state, service)
            assertEquals("草稿", state.current.draft)
            assertNull(state.current.lastRequest)
            state.changeTokenUnit(TokenUnit.M)
        }
        reopen(path) { state ->
            assertEquals(3, state.library.configs.size)
            assertEquals(b.model, state.current.memory.chatModel)
            assertEquals(180000, state.current.memory.chatModel?.inputLimit)
            assertEquals(b.model.id, state.library.defaultModel)
            assertEquals(TokenUnit.M, state.library.tokenUnit)
            assertTrue(state.library.configs.getValue(c.model.id).estimated)
            batch.select(a)
            batch.save(state, service)
            assertEquals(b.model.id, state.library.defaultModel)
            state.tab = Tab.Settings
            state.openServices(service.id)
            batch.select(c)
            batch.save(state, service)
        }
        reopen(path) { state ->
            assertEquals(a.model, state.current.memory.chatModel)
            assertEquals(b.model.id, state.library.defaultModel)
            state.tab = Tab.Settings
            state.panel = Panel.Service
            batch.save(state, service)
            assertEquals(c.model.id, state.library.defaultModel)
            assertEquals(a.model, state.current.memory.chatModel)
        }
    }

    @Test
    fun siliconFlowLocalChatModelsStaySeparateFromRemoteResults() {
        val catalog = listOf(ListedModel("chat"), ListedModel("paint", output = setOf(Modality.Image))).associateBy { it.id }
        for (preset in listOf(ServicePreset.SiliconFlowCN, ServicePreset.SiliconFlowGlobal)) {
            val options = ModelOptions(preset, catalog, emptyMap())
            assertTrue(options.available.isEmpty())
            assertEquals(listOf("chat"), options.local)
            assertEquals(listOf("remote"), options.refreshed(listOf(ListedModel("remote"))).available.toList())
        }
    }

    @Test
    fun localCatalogUsesProviderAndFullModelId() = runBlocking {
        val catalog = bundledCatalog()
        assertEquals(128000, catalog.models("https://api.openai.com/v1")["gpt-4o"]?.capacity)
        assertEquals(393216, catalog.models("https://api.deepseek.com/v1")["deepseek-v4-pro"]?.outputLimit)
        assertTrue(catalog.models(service.url).isEmpty())
        assertTrue(catalog.models("https://api.openai.com/v1").getValue("gpt-image-2").modalities.edit)
        val info = ModelOptions(null, catalog.models("https://api.openai.com/v1"),
            mapOf("gpt-4o" to ListedModel("gpt-4o", 120000))).details("gpt-4o")
        assertEquals(120000, info.capacity)
        assertEquals(16384, info.outputLimit)
        assertContains(info.modalities.input, Modality.Image)
    }

    @Test
    fun refreshedCatalogIsSeparateFromSavedConfiguration() = withDatabase { path ->
        val data = compactCatalog("""{"example":{"api":"https://example.com/v1","models":{
            "A":{"limit":{"context":96000,"input":85000,"output":8000},"reasoning":true},
            "p/A:free":{"limit":{"context":32000,"output":4000},"modalities":{"input":["image"]}}
        }}}""".byteInputStream())
        val batch = ModelBatch(service.id)
        batch.applySelection(listOf("A"), emptySet(), options)
        reopen(path) { batch.save(it, service) }
        val store = ChatStore(path)
        try {
            assertTrue(store.saveCatalog(data))
            assertFails { ModelCatalog(compactCatalog("{}".byteInputStream())) }
        } finally {
            store.close().join()
        }
        reopen(path) { state ->
            state.loadCatalog()
            val models = state.catalog!!.models(service.url)
            assertEquals(8000, models["A"]?.outputLimit)
            assertEquals(85000, models["A"]?.maxInput)
            assertTrue(models.getValue("A").reasoning)
            assertContains(models.getValue("p/A:free").modalities.input, Modality.Image)
            assertEquals(16384, state.current.memory.chatModel?.maxOutput)
        }
    }

    @Test
    fun budgetAndUnitsKeepIntegerPrecision() {
        assertEquals(4096, recommendedOutput(16384, null))
        assertEquals(32000, recommendedOutput(1048576, 393216))
        assertEquals(6385, inputBudget(16384, 9999, null))
        assertEquals("9.999K", TokenUnit.K.format(9999))
        assertEquals("0.009999M", TokenUnit.M.format(9999))
        assertEquals("1M", TokenUnit.M.format(1000000))
        assertEquals("1 Token", TokenUnit.M.format(1))
    }
}
