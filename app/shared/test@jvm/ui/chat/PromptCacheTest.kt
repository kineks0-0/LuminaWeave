package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.data.remote.ReplyDiagnostics
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.chat.components.request.requestOverview
import io.github.kineks0_0.luminaweave.ui.chat.panels.prompt.*
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import io.github.kineks0_0.luminaweave.ui.theme.Palette
import io.github.kineks0_0.luminaweave.ui.theme.RemovalInk
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class PromptCacheTest {
    @Test fun contextBarMovesAndResizesSourcesAndStripesReservedOutput() {
        val model = mutableStateOf(ChatModel("m", "s", "model", 400, 100, maxInput = 240))
        val expanded = mutableStateOf(false)
        val sources = listOf(PreviewGroup("角色设定", "角色设定", 60, emptyList()),
            PreviewGroup("聊天历史", "聊天历史", 40, emptyList()))
        val review = PromptReview(InputBudget(listOf(60, 40), listOf(60, 40), 0, null),
            emptyList(), sources, null, null, null, 0)
        var error = Color.Unspecified
        ImageComposeScene(320, 8) {
            LuminaTheme(true) {
                error = RemovalInk
                ContextBar(review, model.value, expanded.value)
            }
        }.use { scene ->
            var frame = 0L
            fun pixels(): List<Color> {
                Snapshot.sendApplyNotifications()
                return scene.render(frame++ * 16_666_667L).use {
                    val map = it.toComposeImageBitmap().toPixelMap()
                    List(320) { x -> map[x, 4] }
                }
            }
            val closed = pixels()
            assertEquals(Palette.SourceHistory, closed[260])
            expanded.value = true
            val frames = List(24) { pixels() }
            val middle = frames[6]
            val open = frames.last()
            assertTrue(middle.indexOf(Palette.SourceHistory) in 49..191)
            assertTrue(middle.count { it == Palette.SourceHistory } in 33..127)
            assertEquals(Palette.SourceHistory, open[70])
            val stripes = open.slice(81 until 159)
            assertTrue(stripes.distinct().size > 1 && stripes.all { it.red <= Palette.Gray500.red })
            assertEquals(Palette.Gray500, open[185])
            assertTrue(open.slice(209 until 312).all { it == Palette.Gray400 })
            model.value = model.value.copy(maxInput = 80)
            assertEquals(error, pixels()[72])
            expanded.value = false
            repeat(24) { pixels() }
            assertEquals(closed, pixels())
        }
    }

    @Test fun usageDistinguishesMissingCacheDataFromZeroHits() {
        fun overview(event: String): List<String> {
            val diagnostics = ReplyDiagnostics(ServiceProtocol.ChatCompletions, "test", null)
            diagnostics.record(event)
            return requestOverview(Json.parseToJsonElement(diagnostics.result("").overview).jsonObject, false)
        }
        val chat = overview("""{"usage":{"prompt_tokens":21,"prompt_tokens_details":{"cached_tokens":9}}}""")
        assertContains(chat, "缓存命中率\t42.9%")
        assertContains(chat, "缓存未命中\t12 Token")
        val responses = overview("""{"response":{"usage":{"input_tokens":12,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":7}}}}""")
        assertContains(responses, "缓存命中率\t0%")
        assertContains(responses, "缓存写入\t7 Token")
        assertContains(responses, "缓存未命中\t12 Token")
        val deepSeek = overview("""{"usage":{"prompt_cache_hit_tokens":900,"prompt_cache_miss_tokens":100}}""")
        assertContains(deepSeek, "缓存命中率\t90%")
        assertContains(deepSeek, "缓存未命中\t100 Token")
        assertContains(overview("""{"usage":{"prompt_tokens":50}}"""), "缓存命中率\t未知")
        assertContains(overview("""{"usage":{"prompt_tokens":0,"prompt_cache_hit_tokens":0}}"""), "缓存命中率\t未知")
    }

    @Test fun previewLocatesTheChangedFragmentOnlyForTheSameModel() = runBlocking {
        val state = AppState(false)
        val model = ChatModel("m", "s", "model", 8192, 512)
        val service = ChatService("s", "测试", "https://example.invalid", "")
        state.configureModel(model.item(""), service, model)
        val original = state.current
        val scope = RequestScope(original.active.id, original.preset.id, service.endpoint, model)
        original.draft = "到东岸"
        val last = RequestSnapshot(1, 0, original.preview.parts, scope)
        state.chats[0] = Conversation(original.id, original.role, "", "", original.branches, original.active.id,
            null, ChatCompletions, state.library, MessageEvents(), lastRequest = last)
        state.current.draft = "到西岸"
        ImageComposeScene(320, 640) {
            LuminaTheme(dark = false) { PromptPreview(state, false, {}, {}) }
        }.use { scene ->
            var frame = 0L
            fun find(label: String): SemanticsNode? {
                Snapshot.sendApplyNotifications()
                scene.render(frame++ * 16_666_667L).close()
                return scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true).firstOrNull {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.startsWith(label) } == true
                }
            }
            fun tabsTop() = assertNotNull(find("发送顺序")).boundsInRoot.top
            fun toggleDetails() {
                val start = tabsTop()
                assertTrue(assertNotNull(find("预计输入")).config[SemanticsActions.OnClick].action!!.invoke())
                repeat(6) { find("预计输入") }
                val middle = tabsTop()
                repeat(18) { find("预计输入") }
                val end = tabsTop()
                assertTrue(middle > minOf(start, end) && middle < maxOf(start, end))
            }
            withTimeout(5000) { while (find("预计输入") == null) delay(10) }
            assertNotNull(find("预计输入 27 /"))
            assertNotNull(find("变化 1"))
            assertNull(find("预计可复用"))
            val collapsedTop = tabsTop()
            toggleDetails()
            assertTrue(tabsTop() > collapsedTop)
            assertNotNull(find("总上下文 8.192K"))
            assertNotNull(find("可用 7.653K"))
            assertNotNull(find("预留输出 512"))
            val row = assertNotNull(find("预计可复用 22 Token / 81%"))
            assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
            withTimeout(5000) { while (find("本轮输入") == null) delay(10) }
            assertNotNull(find("首个变化 · 本轮输入"))
            assertNotNull(find("本轮输入"))
            toggleDetails()
            assertNull(find("预计可复用"))
            assertNull(find("总上下文"))
            assertEquals(collapsedTop, tabsTop())
            toggleDetails()
            state.library.configs[model.id] = model.copy(modelId = "other")
            withTimeout(5000) { while (find("变化 1") == null) delay(10) }
            assertNull(find("预计可复用"))
            assertNotNull(find("总上下文 8.192K"))
            assertTrue(SemanticsActions.OnClick in assertNotNull(find("预计输入")).config)
        }
    }
}
