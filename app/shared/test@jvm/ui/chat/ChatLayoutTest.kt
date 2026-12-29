package io.github.kineks0_0.luminaweave.ui.chat

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.Artwork
import io.github.kineks0_0.luminaweave.app.Illustration
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.ui.art.displayAspect
import io.github.kineks0_0.luminaweave.ui.chat.components.MemoryEntry
import io.github.kineks0_0.luminaweave.ui.chat.components.message.ReasoningSection
import io.github.kineks0_0.luminaweave.ui.render.RenderCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class ChatLayoutTest {
    @Test fun illustrationReservesRequestedThenMeasuredRatio() {
        val art = Artwork(null)
        val item = Illustration(1, 2, 0, "山水", ratio = ImageRatio.Portrait)
        assertEquals(2f / 3, item.displayAspect(ImageRatio.Auto))
        val saved = art.update(item.copy(image = "a"))
        art.rememberAspect(saved, 800, 600)
        val restored = Illustration.read(art.list(1, 2).single().record())
        assertEquals(4f / 3, restored.displayAspect(ImageRatio.Auto))
        assertEquals(1f, restored.displayAspect(ImageRatio.Square))
        art.update(item.copy(image = "b"))
        art.rememberAspect(saved, 400, 200)
        assertNull(art.list(1, 2).single().aspect)
    }

    @Test fun collapsedReasoningSkipsLayoutAndReusesItOnReopen() = runBlocking {
        val cache = RenderCache()
        var open by mutableStateOf(false)
        val text = "思考".repeat(1200)
        ImageComposeScene(360, 640) {
            ReasoningSection(text, open, {}, seconds = 1, cache = cache)
        }.use { scene ->
            var frame = 0L
            fun render() = scene.render(frame++ * 16_666_667L).close()
            render()
            assertEquals(0, cache.plainSizes.misses)
            repeat(2) {
                open = true
                withTimeout(3000) {
                    do {
                        render()
                        delay(2)
                    } while (scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                        .none { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> line.text == text } == true })
                }
                open = false
                repeat(24) { render() }
            }
            assertEquals(1, cache.plainSizes.misses)
        }
    }

    @Test fun streamingReasoningShowsLatestTextWithoutCachingPartialLayouts() = runBlocking {
        val cache = RenderCache()
        var text by mutableStateOf("思考".repeat(900))
        ImageComposeScene(360, 640) {
            ReasoningSection(text, true, {}, cache = cache)
        }.use { scene ->
            var frame = 0L
            fun render() = scene.render(frame++ * 16_666_667L).close()
            repeat(8) {
                render()
                text += "继续"
            }
            val expected = text + "●"
            withTimeout(3000) {
                do {
                    render()
                    delay(2)
                } while (scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    .none { it.config.getOrNull(SemanticsProperties.Text)?.any { line -> line.text == expected } == true })
            }
            assertEquals(0, cache.plainSizes.misses)
        }
    }

    @Test fun summaryWaitsForClickAndOpensLongSourceOnEveryVisit() = runBlocking {
        var reads = 0
        val viewport = object : State<Int> {
            override val value get() = 480.also { reads++ }
        }
        val record = MemorySummary(1, 2, 1, null, "摘要正文".repeat(500))
        var visits = 0
        ImageComposeScene(360, 640) {
            MemoryEntry(record, viewport, false) { visits++ }
        }.use { scene ->
            var frame = 0L
            fun render() = scene.render(frame++ * 16_666_667L).close()
            render()
            assertEquals(0, reads)
            repeat(2) { i ->
                val row = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                    .single { SemanticsActions.OnClick in it.config }
                assertTrue(row.config[SemanticsActions.OnClick].action!!())
                withTimeout(3000) { while (visits <= i) { render(); delay(2) } }
                render()
            }
            assertEquals(2, visits)
        }
    }
}
