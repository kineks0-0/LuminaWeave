package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.ModelBatch
import io.github.kineks0_0.luminaweave.app.ModelDraft
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.*

class ModelSelectionSheetTest {
    @Test
    fun emptyServiceOffersModelsAndRequiresConfirmationToDelete() {
        val state = AppState(false)
        val service = ChatService("example", "Example", "https://example.com/v1", "fixture")
        state.updateService(service)
        state.openServices(service.id)
        ImageComposeScene(360, 780) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun button(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { node ->
                    SemanticsActions.OnClick in node.config &&
                        (node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true ||
                            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true)
                }.config[SemanticsActions.OnClick].action!!
            settle()
            assertNotNull(button("添加模型"))
            assertTrue(button("编辑Example连接")())
            settle()
            assertTrue(button("删除服务")())
            settle()
            assertTrue(button("取消")())
            settle()
            assertSame(service, state.library.services[service.id])
            assertTrue(button("删除服务")())
            settle()
            assertTrue(button("删除")())
            settle()
            assertTrue(state.library.services.isEmpty())
        }
    }

    @Test
    fun openRouterOnlyRequiresOneKeyAndSavesTextProtocol() = runBlocking {
        val state = AppState(false)
        state.loadCatalog()
        state.openServices()
        ImageComposeScene(360, 780) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            settle()
            val search = nodes().single { SemanticsProperties.EditableText in it.config }.id
            assertTrue(nodes().single { node ->
                SemanticsActions.OnClick in node.config &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "OpenRouter" } == true
            }.config[SemanticsActions.OnClick].action!!())
            settle()
            val fields = nodes().filter { it.id != search && SemanticsProperties.EditableText in it.config }
            assertEquals(1, fields.size)
            assertTrue(SemanticsProperties.Password in fields.single().config)
            val menu = nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "文本协议" } == true
            }
            assertEquals(listOf("文本协议", "OpenAI Chat Completions"), menu.config[SemanticsProperties.Text].map { it.text })
            assertTrue(menu.config[SemanticsActions.OnClick].action!!())
            settle()
            val options = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            assertEquals(listOf("OpenAI Chat Completions", "OpenAI Responses"),
                options.map { it.config[SemanticsProperties.Text].single().text })
            assertTrue(options.last().config[SemanticsActions.OnClick].action!!())
            settle()
            assertTrue(nodes().single { SemanticsProperties.Password in it.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("fixture")))
            settle()
            assertTrue(nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "仅保存连接" } == true
            }.config[SemanticsActions.OnClick].action!!())
            val saved = state.library.services.values.single { it.preset == ServicePreset.OpenRouter }
            assertEquals(ServiceProtocol.Responses, saved.protocol)
            assertEquals("fixture", saved.key)
        }
    }

    @Test
    fun imageProviderOpensDedicatedConnectionWithImagesEndpoint() {
        val state = AppState(false)
        state.openServices()
        ImageComposeScene(360, 780) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            settle()
            assertTrue(nodes().single { node ->
                SemanticsActions.OnClick in node.config &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "OpenAI Images" } == true
            }.config[SemanticsActions.OnClick].action!!())
            settle()
            assertTrue(nodes().any {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "https://api.openai.com/v1/images"
            })
        }
    }

    @Test
    fun dedicatedImageEditorSavesWithoutModalityControls() = runBlocking {
        val state = AppState(false)
        val service = ChatService("art", "画图", "https://example.com/v1", "", protocol = ServiceProtocol.Images)
        val source = ModelSources(state, this).get(service, ModelCatalog("https://example.com\tpaint\t\t\t\t\ttext,image\timage"))
        val draft = ModelDraft(ChatModel("img", service.id, "paint", 8192, 512))
        var saved: ModelDraft? = null
        ImageComposeScene(360, 780) {
            LuminaTheme(false) {
                androidx.compose.foundation.layout.Column {
                    ModelEditor(draft, source, emptySet(), state.library.tokenUnit, "保存") { saved = it }
                }
            }
        }.use { scene ->
            repeat(4) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            val labels = nodes.flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            assertTrue(labels.none { it in setOf("输入", "输出", "支持参考图和图生图", "上下文容量") })
            assertTrue(nodes.single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "保存" } == true
            }.config[SemanticsActions.OnClick].action!!())
            val types = assertNotNull(saved).model.modalities
            assertTrue(types.edit)
            assertEquals(setOf(Modality.Image), types.output)
        }
    }

    @Test
    fun switchingRouterProtocolPreservesSelectedModelsBeforeReload() = runBlocking {
        val art = ListedModel("art", output = setOf(Modality.Image), maxReferences = 3)
        val judge = ListedModel("judge", output = setOf(Modality.Decisions))
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = listOf(art, judge)
        })
        val sources = ModelSources(state, this)
        val catalog = ModelCatalog("example\tA\t128000\t\t\t")
        fun source(protocol: ServiceProtocol) = sources.get(
            ChatService("router", "OpenRouter", ServicePreset.OpenRouter.baseUrl, "fixture", protocol = protocol), catalog)
        val chat = source(ServiceProtocol.ChatCompletions)
        chat.load()
        yield()
        val batch = ModelBatch("router")
        batch.applySelection(chat.options.available, emptySet(), chat.options)
        val responses = source(ServiceProtocol.Responses)
        assertFalse(responses.fetched)
        batch.applySelection(batch.rows.map { it.model.modelId } + "text", emptySet(), responses.options)
        assertEquals(listOf(art.modalities, judge.modalities, Modalities()), batch.rows.map { it.model.modalities })
    }

    @Test
    fun partialRefreshPreservesSelectedImageCapabilitiesWhenApplying() = runBlocking {
        val chat = ListedModel("chat")
        val edit = ListedModel("edit", input = setOf(Modality.Image), output = setOf(Modality.Image), maxReferences = 3)
        var models = listOf(chat, edit)
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = models
        })
        val service = ChatService("ou", "OpenUncensored", ServicePreset.OpenUncensored.baseUrl, "fixture")
        val source = ModelSources(state, this).get(service, ModelCatalog("example\tA\t128000\t\t\t"))
        source.load()
        yield()
        source.pending.value = setOf(edit.id)
        models = listOf(chat)
        source.load(refresh = true)
        yield()
        assertEquals("未获取到生图模型", source.error)
        assertEquals(listOf(chat.id), source.options.available.toList())
        val batch = ModelBatch(service.id)
        batch.applySelection(source.pending.value, emptySet(), source.options)
        assertEquals(edit.modalities, batch.rows.single().model.modalities)
        assertNull(batch.chatChoice)
    }

    @Test
    fun outputMenuCombinesWithSearchAndKeepsSelectionsAcrossTypes() = runBlocking {
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = listOf(
                ListedModel("vision", input = setOf(Modality.Text, Modality.Image)),
                ListedModel("art", output = setOf(Modality.Image)),
                ListedModel("both", output = setOf(Modality.Text, Modality.Image)),
                ListedModel("judge", output = setOf(Modality.Decisions))
            )
        })
        val service = ChatService("test", "Test", "https://example.com/v1", "")
        val source = ModelSources(state, this).get(service, ModelCatalog("example\tA\t128000\t\t\t"))
        source.load()
        yield()
        ImageComposeScene(320, 720) {
            LuminaTheme(true) {
                ChooseModels(source, emptySet(), emptyList(), false, state.library.tokenUnit, {}, source.pending) {}
            }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                Snapshot.sendApplyNotifications()
                scene.render(time++ * 16_666_667L).close()
            }
            fun node(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
            fun click(label: String) {
                assertTrue(node(label).config[SemanticsActions.OnClick].action!!())
                settle()
            }
            settle()
            assertTrue(SemanticsProperties.Disabled in node("只看已选 0").config)
            click("全部")
            click("图像")
            click("全选结果")
            assertEquals(setOf("art", "both"), source.pending.value)
            click("图像")
            click("文本")
            click("取消选中结果")
            assertEquals(setOf("art"), source.pending.value)
            click("全选结果")
            assertEquals(setOf("art", "vision", "both"), source.pending.value)
            click("文本")
            click("判别")
            click("全选结果")
            assertTrue("judge" in source.pending.value)
            click("判别")
            click("全部")
            click("只看已选 4")
            source.batchList.query = "JUD"
            settle()
            assertTrue(node("匹配 1").positionInRoot.y < node("全部").positionInRoot.y)
            click("取消选中结果")
            assertEquals(setOf("art", "vision", "both"), source.pending.value)
            source.batchList.query = ""
            settle()
            click("取消选中结果")
            assertTrue(source.pending.value.isEmpty())
            click("只看已选 0")
            assertFalse(source.batchList.onlySelected)
            assertTrue(node("只看已选 0").positionInRoot.y > node("judge").positionInRoot.y)
        }
    }

    @Test
    fun firstLoadExpandsTheSheetAndRefreshKeepsRowsVisible() = runBlocking {
        var response = CompletableDeferred<List<ListedModel>>()
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = response.await()
        })
        val service = ChatService("test", "Test", "https://example.com/v1", "")
        val source = ModelSources(state, this).get(service, ModelCatalog("example\tA\t128000\t\t\t"))
        ImageComposeScene(360, 780) {
            ChooseModels(source, emptySet(), emptyList(), false, state.library.tokenUnit, {}, source.pending, direct = true) {}
        }.use { scene ->
            var time = 0L
            fun frames(count: Int) = repeat(count) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun top(label: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
                .positionInRoot.y
            fun height() = top("应用（0）") - top("选择模型")
            frames(32)
            yield()
            assertTrue(source.loading)
            val scroll = source.batchList.scroll
            assertTrue(scroll.layoutInfo.visibleItemsInfo.isEmpty())
            val loadingHeight = height()
            response.complete(List(30) { ListedModel("model-$it") })
            yield()
            frames(6)
            assertTrue(scroll.layoutInfo.visibleItemsInfo.isNotEmpty())
            val expandingHeight = height()
            frames(24)
            assertTrue(loadingHeight < expandingHeight && expandingHeight < height())
            scroll.requestScrollToItem(5, 10)
            frames(2)
            response = CompletableDeferred()
            val refresh = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("刷新模型列表") == true }
            assertTrue(refresh.positionInRoot.y < top("全部"))
            assertTrue(refresh.config[SemanticsActions.OnClick].action!!())
            frames(20)
            assertTrue(source.loading)
            assertEquals(5, scroll.layoutInfo.visibleItemsInfo.first().index)
            response.complete(List(30) { ListedModel("model-$it") })
            yield()
        }
    }
}
