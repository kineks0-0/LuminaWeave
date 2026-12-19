package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.data.local.ChatStore
import io.github.kineks0_0.luminaweave.data.local.saveCatalog
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.data.remote.bundledCatalog
import io.github.kineks0_0.luminaweave.data.remote.compactCatalog
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ModelBatchTest {
    private val service = ChatService("example", "Example", "https://example.com/v1", "")
    private val listed = listOf(ListedModel("A", 128000, outputLimit = 16384),
        ListedModel("B", 256000, EffortSupport.DeepSeek, 180000, 64000)).associateBy { it.id }
    private val options = ModelOptions(null, emptyMap(), listed)
    private fun ModelBatch.save(state: AppState) = state.configureModels(service,
        rows.map { it.model.item(it.displayName) to it.model }, checkNotNull(selected))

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
            batch.save(state)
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
            batch.save(state)
            assertEquals(b.model.id, state.library.defaultModel)
            state.tab = Tab.Settings
            state.openServices(service.id)
            batch.select(c)
            batch.save(state)
        }
        reopen(path) { state ->
            assertEquals(a.model, state.current.memory.chatModel)
            assertEquals(b.model.id, state.library.defaultModel)
            state.tab = Tab.Settings
            state.panel = Panel.Service
            batch.save(state)
            assertEquals(c.model.id, state.library.defaultModel)
            assertEquals(a.model, state.current.memory.chatModel)
        }
    }

    @Test
    fun localCatalogUsesProviderAndFullModelId() = runBlocking {
        val catalog = bundledCatalog()
        assertEquals(128000, catalog.models("https://api.openai.com/v1")["gpt-4o"]?.capacity)
        assertEquals(393216, catalog.models("https://api.deepseek.com/v1")["deepseek-v4-pro"]?.outputLimit)
        assertTrue(catalog.models(service.url).isEmpty())
        val info = ModelOptions(null, catalog.models("https://api.openai.com/v1"),
            mapOf("gpt-4o" to ListedModel("gpt-4o", 120000))).details("gpt-4o")
        assertEquals(120000, info.capacity)
        assertEquals(16384, info.outputLimit)
        assertTrue(info.images)
    }

    @Test
    fun refreshedCatalogIsSeparateFromSavedConfiguration() = withDatabase { path ->
        val data = compactCatalog("""{"example":{"api":"https://example.com/v1","models":{
            "A":{"limit":{"context":96000,"input":85000,"output":8000},"reasoning":true},
            "p/A:free":{"limit":{"context":32000,"output":4000},"modalities":{"input":["image"]}}
        }}}""".byteInputStream())
        val batch = ModelBatch(service.id)
        batch.applySelection(listOf("A"), emptySet(), options)
        reopen(path) { batch.save(it) }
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
            assertTrue(models.getValue("p/A:free").images)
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
