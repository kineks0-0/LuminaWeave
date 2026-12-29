package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import coil3.PlatformContext
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.ArtUse
import io.github.kineks0_0.luminaweave.app.Illustration
import io.github.kineks0_0.luminaweave.app.StylePreset
import io.github.kineks0_0.luminaweave.data.local.library.libraryImageLoader
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.asPackage
import io.github.kineks0_0.luminaweave.platform.portraitPng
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
    private inline fun ImageComposeScene.edit(block: EditorScene.() -> Unit) = use { EditorScene(it).block() }

    private class EditorScene(val scene: ImageComposeScene) {
        private var frame = 0L
        fun settle() = repeat(32) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun labels(text: String) = nodes().filter { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == text } == true }
        fun click(text: String) {
            val node = labels(text).single()
            assertFalse(SemanticsProperties.Disabled in node.config)
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            settle()
        }
        fun replace(value: String, text: String) {
            assertTrue(nodes().single { it.config.getOrNull(SemanticsProperties.EditableText)?.text == value }
                .config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
            settle()
        }
        init { settle() }
    }

    @Test
    fun switchingStylesOnlyReplacesExplicitSampleInputs() = runBlocking {
        val state = AppState(false)
        val sample = LibraryImage.Bytes(portraitPng(null, "云"))
        val base = LibraryImage.Bytes(byteArrayOf(1))
        val refs = listOf<LibraryImage>(LibraryImage.Bytes(byteArrayOf(2)))
        state.art.saveStyle(StylePreset("晴", "蓝天"), listOf(sample))
        state.art.saveStyle(StylePreset("雨", "墨色"), listOf(sample))
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        for (dark in listOf(false, true)) {
            val choice = mutableStateOf(StyleChoice(""))
            ImageComposeScene(320, 720) {
                CompositionLocalProvider(LocalLibraryImages provides loader) {
                    LuminaTheme(dark, AppearanceSettings(seed = 0xff236b58.toInt())) {
                        Column { StyleSetting(state, choice.value, emptyList(), emptyList(), allowInputs = true) { choice.value = it } }
                    }
                }
            }.edit {
                click("从图片提取")
                click("晴")
                click("使用画风")
                assertEquals("蓝天", choice.value.text)
                assertEquals(1, choice.value.samples?.size)
                assertTrue(choice.value.extraInputs(refs, base).isEmpty())
                click("蓝天")
                click("用于图生图")
                click("使用画风")
                val selected = choice.value.selected.single()
                assertEquals(listOf(selected), choice.value.extraInputs(refs, base))
                assertTrue(choice.value.extraInputs(refs, selected).isEmpty())
                click("蓝天")
                click("雨")
                click("使用画风")
                assertEquals("墨色", choice.value.text)
                assertTrue(choice.value.extraInputs(refs, base).isEmpty())
                click("墨色")
                if (!dark) {
                    replace("墨色", "浓墨")
                    click("另存为")
                    replace("", "雨")
                    assertTrue(labels("已有同名预设").isNotEmpty())
                    replace("雨", "雪")
                    click("保存")
                    assertEquals("墨色", state.art.styles.single { it.name == "雨" }.text)
                    assertEquals("浓墨", state.art.styles.single { it.name == "雪" }.text)
                } else {
                    click("用于图生图")
                    click("使用画风")
                    click("墨色")
                    replace("墨色", "临时草稿")
                    assertTrue(nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("管理画风预设") == true }
                        .config[SemanticsActions.OnClick].action!!.invoke())
                    settle()
                    click("删除预设")
                    assertTrue(labels("删除预设「雨」？").isNotEmpty())
                    click("删除预设")
                    click("关闭")
                    assertEquals("墨色", choice.value.text)
                    assertNull(choice.value.preset)
                    assertTrue(choice.value.extraInputs(refs, base).isEmpty())
                    click("墨色")
                }
                click("清除画风")
                assertEquals("", choice.value.text)
                assertTrue(choice.value.samples.orEmpty().isEmpty())
            }
        }
        loader.shutdown()
    }

    @Test
    fun onlyNewGenerationRemembersStyleEvenWhenServiceIsUnavailable() = runBlocking {
        val state = AppState(false)
        val role = state.current.role
        val service = ChatService("local", "本地", "http://localhost", "", requiresKey = true)
        val model = ChatModel("draw", service.id, "draw", 8192, 512, modalities = Modalities(output = setOf(Modality.Image)))
        state.configureModel(model.item("绘画"), service, model)
        val message = ChatMessage(1, 0, false, "灯塔")
        val old = Illustration(state.current.id, message.id, 0, message.text, style = "旧画风")
        state.art.saveStyle(StylePreset("海", "深蓝"), listOf(LibraryImage.Bytes(portraitPng(null, "海"))))
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        for (original in listOf(old, old.copy(error = "失败"), null)) {
            state.art.rememberStyle(role.id, ArtUse.Illustration, "上次画风")
            ImageComposeScene(320, 720) {
                CompositionLocalProvider(LocalLibraryImages provides loader) {
                    LuminaTheme(false) { ArtEditor(state, role, "生成插图", emptyList(), message, original, close = {}) }
                }
            }.edit {
                click(original?.style ?: "上次画风")
                click("海")
                assertTrue(labels("用于图生图").isEmpty())
                click("使用画风")
                assertEquals("上次画风", state.art.lastStyle(role.id, ArtUse.Illustration))
                click(if (original == null) "整理并生成 1 张" else "生成 1 张")
                assertEquals(if (original == null) "深蓝" else "上次画风", state.art.lastStyle(role.id, ArtUse.Illustration))
                if (original == null) {
                    click("深蓝")
                    click("清除画风")
                    assertEquals("深蓝", state.art.lastStyle(role.id, ArtUse.Illustration))
                    click("整理并生成 1 张")
                    assertEquals("", state.art.lastStyle(role.id, ArtUse.Illustration))
                }
            }
        }
        loader.shutdown()
    }

    @Test
    fun textOnlyEditorExtractsStyleOnDemandAndKeepsTheScene() = runBlocking {
        var requests = 0
        val client = object : ChatClient by ChatCompletions {
            override suspend fun describeImages(
                service: ChatService, model: ChatModel, instruction: String, images: List<ByteArray>
            ): String {
                requests++
                assertEquals("vision", model.id)
                assertEquals(1, images.size)
                return "淡彩水墨"
            }
        }
        val state = AppState(false, client = client)
        val service = ChatService("local", "本地", "http://localhost", "")
        val vision = ChatModel("vision", service.id, "vision", 8192, 512,
            modalities = Modalities(input = setOf(Modality.Text, Modality.Image)))
        val draw = vision.copy(id = "draw", modelId = "draw", modalities = Modalities(output = setOf(Modality.Image)))
        state.configureModel(vision.item("识图"), service, vision)
        state.configureModel(draw.item("绘画"), service, draw)
        val message = ChatMessage(1, 0, false, "海边的灯塔")
        val refs = listOf(LibraryImage.Bytes(portraitPng(null, "海")))
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        ImageComposeScene(320, 720) {
            CompositionLocalProvider(LocalLibraryImages provides loader) {
                LuminaTheme(true, AppearanceSettings(seed = 0xff236b58.toInt())) {
                    ArtEditor(state, state.current.role, "生成插图", refs, message, close = {})
                }
            }
        }.edit {
            click("从图片提取")
            assertEquals(0, requests)
            click("提取画风")
            withTimeout(5000) {
                while (nodes().none { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "淡彩水墨" }) {
                    delay(10)
                    settle()
                }
            }
            click("使用画风")
            assertEquals(1, requests)
            assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == message.text })
            assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "淡彩水墨" } == true })
        }
        loader.shutdown()
    }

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
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
        for (dark in listOf(false, true)) {
            ImageComposeScene(320, 680) {
                CompositionLocalProvider(LocalLibraryImages provides loader, LocalNavigationEventDispatcherOwner provides owner) {
                    LuminaTheme(dark, AppearanceSettings(seed = 0xff236b58.toInt())) {
                        Column { ChatPluginsPanel(state) {} }
                    }
                }
            }.use { scene ->
                var time = 0L
                fun settle() = repeat(24) { scene.render(time++ * 16_666_667L).close() }
                fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                fun button(name: String) = nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == name } == true
                }
                fun shortcut() = button("生成插图")
                settle()
                assertTrue(button("对话插图").config[SemanticsActions.OnClick].action!!.invoke())
                settle()
                assertTrue(SemanticsProperties.Disabled in shortcut().config)
                messages.add(ChatMessage(1, 0, false, "海边的灯塔"))
                messages.add(ChatMessage(2, 1, true, "继续"))
                settle()
                assertFalse(state.imageTasks.automatic(state.current))
                assertFalse(SemanticsProperties.Disabled in shortcut().config)
                assertTrue(shortcut().config[SemanticsActions.OnClick].action!!.invoke())
                settle()
                assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "图片比例" } == true })
                assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "海边的灯塔" })
            }
            messages.clear()
        }
        loader.shutdown()
    }
}
