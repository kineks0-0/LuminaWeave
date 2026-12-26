package io.github.kineks0_0.luminaweave.plugins

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import com.openui.compose.*
import com.openui.intelligentui.IntelligentUI
import com.openui.intelligentui.IntelligentUITheme
import com.openui.intelligentui.IntelligentUIImageLoader
import com.openui.intelligentui.LocalIntelligentUIImageLoader
import io.github.kineks0_0.luminaweave.sdk.LocalBlockDiagnostics
import io.github.kineks0_0.luminaweave.sdk.MarkdownBlockPlugin
import kotlinx.serialization.json.*

object OpenUIPlugin : MarkdownBlockPlugin {
    override val id = "luminaweave.openui"
    override val name = "OpenUI"
    override val language = "openui-lang"
    // IntelligentUI 1.3.1 + IntelligentUIPromptOptions，按会话的独立 Markdown 围栏规则调整。
    override val instruction: String by lazy {
        checkNotNull(OpenUIPlugin::class.java.getResourceAsStream("/openui/system-prompt.txt"))
            .bufferedReader().use { it.readText().trimEnd() }
    }

    private val noImages = IntelligentUIImageLoader { null }

    @Composable
    override fun Render(
        source: String, streaming: Boolean, images: Boolean, saved: String?, save: (String) -> Unit,
        choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit
    ) {
        var empty by remember { mutableStateOf(false) }
        val report = LocalBlockDiagnostics.current
        val loader = if (images) LocalIntelligentUIImageLoader.current else noImages
        CompositionLocalProvider(LocalIntelligentUIImageLoader provides loader) {
            IntelligentUITheme(darkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
                OpenUIView(
                    source, streaming, OpenUILibrary.IntelligentUI, state = rememberOpenUIState(saved),
                    modifier = Modifier.onSizeChanged { empty = it.height == 0 },
                    onStateUpdate = { save(it.toJson()) },
                    onError = { errors -> report?.invoke(errors.takeIf { it.isNotEmpty() }?.joinToString("\n")) },
                    onAction = { event ->
                        if (event is OpenUIActionEvent.ContinueConversation) {
                            val data = buildJsonObject {
                                event.formState?.toJson()?.takeUnless { it == "{}" }?.let {
                                    put("formState", Json.parseToJsonElement(it))
                                }
                                event.context?.let { put("context", Json.parseToJsonElement(it.toJson())) }
                            }
                            choose(event.message, data.takeIf { it.isNotEmpty() })
                        }
                    }
                )
            }
        }
        // SDK 报错时仍可能绘制出部分内容。
        if (!streaming && empty) fallback()
    }
}
