package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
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
            button("编辑Example连接")()
            settle()
            button("删除服务")()
            settle()
            button("取消")()
            settle()
            assertSame(service, state.library.services[service.id])
            button("删除服务")()
            settle()
            button("删除")()
            settle()
            assertTrue(state.library.services.isEmpty())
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
            source.load(refresh = true)
            frames(20)
            assertEquals(5, scroll.layoutInfo.visibleItemsInfo.first().index)
            response.complete(List(30) { ListedModel("model-$it") })
            yield()
        }
    }
}
