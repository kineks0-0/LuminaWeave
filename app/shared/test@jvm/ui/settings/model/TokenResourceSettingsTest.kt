package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.domain.llm.TokenResource
import io.github.kineks0_0.luminaweave.domain.llm.ResourceState
import kotlin.test.Test
import kotlin.test.assertTrue

class TokenResourceSettingsTest {
    @Test
    fun opensAllTokenizerResources() {
        ImageComposeScene(360, 780) { TokenResourceSettings() }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) {
                scene.render(time).close()
                time += 16_666_667L
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun SemanticsNode.hasText(text: String) =
                config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
            settle()
            assertTrue(nodes().single { it.hasText("分词资源") }.config[SemanticsActions.OnClick].action!!())
            settle()
            for (resource in TokenResource.entries) {
                assertTrue(nodes().any { it.hasText(resource.label) }, resource.label)
            }
        }
    }

    @Test
    fun downloadActionShowsProgressUntilLoaded() {
        val state = mutableStateOf(ResourceState.Missing)
        val percent = mutableStateOf(0)
        ImageComposeScene(360, 120) {
            ResourceAction(TokenResource.Qwen3, state.value, percent.value) {}
        }.use { scene ->
            var time = 0L
            fun checkLabel(label: String) {
                repeat(20) {
                    scene.render(time).close()
                    time += 16_666_667L
                }
                val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                assertTrue(nodes.any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
                }, label)
                if (state.value == ResourceState.Downloading) {
                    assertTrue(nodes.any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) })
                }
            }
            checkLabel("下载")
            state.value = ResourceState.Downloading
            percent.value = 37
            checkLabel("37%")
            percent.value = 100
            checkLabel("加载中…")
            state.value = ResourceState.Ready
            checkLabel("已下载")
            state.value = ResourceState.Failed
            checkLabel("重试")
        }
    }
}
