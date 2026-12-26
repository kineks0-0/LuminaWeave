package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import coil3.PlatformContext
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.Illustration
import io.github.kineks0_0.luminaweave.data.local.libraryImageLoader
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.domain.plugin.asPackage
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import io.github.kineks0_0.luminaweave.ui.chat.panels.ChatPluginsPanel
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import kotlin.test.*

class IllustrationPanelTest {
    @Test
    fun fitUsesOriginalProportionsUnlessADisplayRatioIsSelected() = runBlocking {
        val state = AppState(false)
        val message = ChatMessage(1, 0, false, "灯塔")
        val bytes = ByteArrayOutputStream().apply {
            val image = BufferedImage(120, 240, BufferedImage.TYPE_INT_RGB)
            for (y in 80 until 160) for (x in 0 until 120) image.setRGB(x, y, 0xff0000)
            ImageIO.write(image, "png", this)
        }.toByteArray()
        state.art.update(Illustration(state.current.id, message.id, 0, message.text), bytes)
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        ImageComposeScene(320, 800) {
            CompositionLocalProvider(LocalLibraryImages provides loader, LocalArtState provides state) {
                Column { ReplyArt(state.current, message) }
            }
        }.use { scene ->
            var frame = 0L
            suspend fun size(width: Float, height: Float) {
                withTimeout(5000) {
                    do {
                        scene.render(frame++ * 16_666_667L).close()
                        val image = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                            .single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("插图") == true }
                        val bounds = image.boundsInRoot
                        if (bounds.width == width && bounds.height == height) break
                        delay(10)
                    } while (true)
                }
            }
            size(320f, 640f)
            state.illustrationSettings.put("fit", "height")
            size(112f, 224f)
            state.illustrationSettings.put("displayRatio", ImageRatio.Vertical.name)
            size(126f, 224f)
            state.illustrationSettings.put("fit", "width")
            state.illustrationSettings.put("displayRatio", ImageRatio.Widescreen.name)
            size(320f, 180f)
            scene.render(frame++ * 16_666_667L).use {
                val pixels = it.toComposeImageBitmap().toPixelMap()
                assertTrue(pixels[20, 28].red > .9f && pixels[300, 168].red > .9f)
            }
            state.illustrationSettings.put("displayRatio", ImageRatio.Auto.name)
            size(320f, 640f)
        }
        loader.shutdown()
    }

    @Test
    fun editorKeepsTextDragsInsideAndResistsShortDismissals() {
        val state = AppState(false)
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        val message = ChatMessage(1, 0, false, "清晨的灯塔\n".repeat(12))
        var closed = false
        ImageComposeScene(360, 760) {
            CompositionLocalProvider(LocalLibraryImages provides loader) {
                LuminaTheme(false) {
                    ArtEditor(state, state.current.role, "生成插图", emptyList(), message, close = { closed = true })
                }
            }
        }.use { scene ->
            var frame = 0L
            fun settle(n: Int = 36) = repeat(n) { scene.render(frame++ * 16_666_667L).close() }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun title() = nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == "生成插图" } == true
            }.boundsInWindow
            fun drag(start: Offset, dy: Float, hold: Boolean = false): Float {
                val top = title().top
                fun touch(type: PointerEventType, delta: Float) {
                    scene.sendPointerEvent(type, start + Offset(0f, delta), timeMillis = frame * 17, type = PointerType.Touch)
                    settle(1)
                }
                touch(PointerEventType.Press, 0f)
                for (i in 1..8) touch(PointerEventType.Move, dy * i / 8)
                val distance = title().top - top
                if (hold) settle(12)
                touch(PointerEventType.Release, dy)
                settle(60)
                return distance
            }
            settle()
            val before = title()
            val field = nodes().first { it.config.getOrNull(SemanticsProperties.EditableText)?.text?.contains("灯塔") == true }
            val center = field.boundsInWindow.center
            for (dy in listOf(220f, -280f, -220f, 280f, 220f)) {
                assertEquals(0f, drag(center, dy))
                assertFalse(closed)
                assertEquals(before.top, title().top)
            }
            assertTrue(drag(before.center, 72f) in 1f..36f)
            assertFalse(closed)
            assertEquals(before.top, title().top)
            drag(before.center, 240f, hold = true)
            assertTrue(closed)
        }
        loader.shutdown()
    }

    @Test
    fun manualEditorUsesTheLastReplyWithAutomaticImagesOff() {
        val state = AppState(false)
        state.plugins.installed.add(IllustrationPlugin.asPackage().copy(enabled = true))
        val messages = state.current.active.messages
        messages.clear()
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        for (dark in listOf(false, true)) {
            ImageComposeScene(320, 680) {
                CompositionLocalProvider(LocalLibraryImages provides loader) {
                    LuminaTheme(dark, AppearanceSettings(seed = 0xff236b58.toInt())) {
                        Column { ChatPluginsPanel(state) {} }
                    }
                }
            }.use { scene ->
                var time = 0L
                fun settle() = repeat(24) { scene.render(time++ * 16_666_667L).close() }
                fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                fun shortcut() = nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == "生成插图" } == true
                }
                settle()
                assertTrue(SemanticsProperties.Disabled in shortcut().config)
                messages.add(ChatMessage(1, 0, false, "海边的灯塔"))
                messages.add(ChatMessage(2, 1, true, "继续"))
                settle()
                assertFalse(state.imageTasks.automatic(state.current))
                assertFalse(SemanticsProperties.Disabled in shortcut().config)
                shortcut().config[SemanticsActions.OnClick].action!!.invoke()
                settle()
                assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "图片比例" } == true })
                assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "海边的灯塔" })
            }
            messages.clear()
        }
        loader.shutdown()
    }
}
