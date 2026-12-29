package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.*
import io.github.kineks0_0.luminaweave.app.Wallpaper
import io.github.kineks0_0.luminaweave.domain.library.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.*
import coil3.PlatformContext
import coil3.request.ImageRequest
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.data.local.library.libraryImageLoader
import io.github.kineks0_0.luminaweave.ui.AppContent
import io.github.kineks0_0.luminaweave.ui.render.ChatHint
import io.github.kineks0_0.luminaweave.ui.render.LocalChatBars
import io.github.kineks0_0.luminaweave.ui.theme.Ink
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class WallpaperTest {
    @Test
    fun wallpaperStylesRoundTripWithOldAndNewFormats() {
        assertEquals(WallpaperStyle(.35f), WallpaperStyle.read("0.35"))
        assertEquals(WallpaperStyle(.4f, dark = true), WallpaperStyle.read("""{"shade":0.4,"dark":true}"""))
        assertEquals(WallpaperStyle(blur = .5f), WallpaperStyle.read(WallpaperStyle(blur = .5f).payload()))
        for (hint in HintStyle.entries) {
            val style = WallpaperStyle(hintStyle = hint)
            assertEquals(style, WallpaperStyle.read(style.payload()))
        }
    }

    @Test
    fun onlyDefaultHintsFollowTheThemeWithAWallpaper() {
        val state = AppState(false)
        val chat = state.current
        val picture = LibraryImage.Bytes(byteArrayOf(1))
        val night = mutableStateOf(false)
        var ink = Color.Unspecified
        ImageComposeScene(240, 80) {
            LuminaTheme(night.value) {
                val wall = state.art.wallpaper(chat) ?: state.art.wallpaper(chat, true)
                val bars = chatBarColors(wall?.style, null).withWallpaper(wall)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().then(bars.wallpaper?.capture() ?: Modifier).drawBehind {
                        drawRect(Color.Black)
                        drawRect(Color.White, size = size.copy(width = size.width / 2))
                    })
                    CompositionLocalProvider(LocalChatBars provides bars) {
                        ChatHint {
                            ink = Ink
                            Spacer(Modifier.size(80.dp, 24.dp))
                        }
                    }
                }
            }
        }.use { scene ->
            var time = 0L
            fun middle(): Float {
                repeat(3) { scene.render(time++ * 16_666_667L).close() }
                return scene.render(time++ * 16_666_667L).use {
                    it.toComposeImageBitmap().toPixelMap()[121, 40].red
                }
            }
            val role = Wallpaper(picture)
            assertEquals(0f, middle())
            state.art.setWall(chat, role, role = true)
            val dark = middle()
            assertTrue(dark in 0.10f..0.30f, "模糊后的深色底板 $dark")
            assertEquals(Color.White, ink)
            night.value = true
            assertEquals(dark, middle())
            val light = role.copy(style = WallpaperStyle(hintStyle = HintStyle.Light))
            state.art.setWall(chat, light)
            assertTrue(middle() in 0.70f..0.95f)
            assertTrue(ink.red < .1f)
            state.art.setWall(chat, light.withPicture(null))
            assertEquals(0f, middle())
            assertEquals(Color.White, ink)
            state.art.setWall(chat, null)
            assertEquals(dark, middle())
            state.art.setWall(chat, Wallpaper(picture, WallpaperStyle(hintStyle = HintStyle.Shadow)))
            assertEquals(0f, middle())
            assertEquals(Color.White, ink)
            state.art.setWall(chat, Wallpaper(picture, WallpaperStyle(hintStyle = HintStyle.Default)))
            assertEquals(0f, middle())
            assertEquals(Color.White, ink)
            night.value = false
            assertEquals(0f, middle())
            assertTrue(ink.red < .1f)
        }
    }

    @Test
    fun samplesOnlyTheVisibleEdgesAfterCenterCrop() {
        val image = ImageBitmap(100, 200)
        val canvas = Canvas(image)
        canvas.drawRect(Rect(0f, 50f, 100f, 100f), Paint().apply { color = Color.Red })
        canvas.drawRect(Rect(0f, 100f, 100f, 150f), Paint().apply { color = Color.Blue })
        val square = IntSize(100, 100)
        assertEquals(Color.Red, image.edgeColor(square, true))
        assertEquals(Color.Blue, image.edgeColor(square, false))
    }

    @Test
    fun wallpaperBlurSoftensOnlyTheImage() = runBlocking {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            color = java.awt.Color.WHITE
            fillRect(0, 0, 100, 200)
            dispose()
        }
        val picture = LibraryImage.Bytes(ByteArrayOutputStream().apply { ImageIO.write(image, "png", this) }.toByteArray())
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(picture).build())
        val blur = mutableStateOf(0f)
        ImageComposeScene(200, 200) {
            CompositionLocalProvider(LocalLibraryImages provides loader) {
                WallpaperPreview(Wallpaper(picture, WallpaperStyle(shade = 0f, blur = blur.value))) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Spacer(Modifier.size(4.dp).background(Color.Red))
                    }
                }
            }
        }.use { scene ->
            var time = 0L
            fun sample(value: Float): Float {
                blur.value = value
                repeat(5) { scene.render(time++ * 16_666_667L).close() }
                return scene.render(time++ * 16_666_667L).use { frame ->
                    val pixels = frame.toComposeImageBitmap().toPixelMap()
                    assertEquals(Color.Red, pixels[100, 100])
                    assertEquals(Color.White, pixels[0, 100])
                    pixels[110, 100].green
                }
            }
            assertEquals(0f, sample(0f))
            val half = sample(.5f)
            assertTrue(half > 0f && sample(1f) > half)
            assertEquals(0f, sample(0f))
        }
        loader.shutdown()
    }

    @Test
    fun previewBlurFadesAlongBothGradients() {
        val edge = EdgeGradient(Color.Red.toArgb(), opacity = 0f)
        ImageComposeScene(100, 200) {
            WallpaperPreview(Wallpaper(null, WallpaperStyle(top = edge, bottom = edge))) {
                Box(Modifier.fillMaxSize().background(Color.Black).drawBehind {
                    drawRect(Color.White, size = size.copy(width = size.width / 2))
                })
            }
        }.use { scene ->
            scene.render(0L).use { frame ->
                val pixels = frame.toComposeImageBitmap().toPixelMap()
                for (y in listOf(0, 199)) {
                    val middle = if (y == 0) 10 else 189
                    assertEquals(pixels[51, y].green, pixels[51, y].red)
                    assertTrue(pixels[51, y].green > pixels[51, middle].green)
                    assertTrue(pixels[51, middle].green > .09f)
                }
                assertEquals(Color.Black, pixels[51, 100])
            }
        }
    }

    @Test
    fun previewGradientsFadeFromTranslucentEdges() {
        val style = WallpaperStyle(1f, EdgeGradient(Color.Red.toArgb(), 1f), EdgeGradient(Color.Blue.toArgb(), 1f))
        ImageComposeScene(100, 200) {
            WallpaperPreview(Wallpaper(null, style)) {
                Box(Modifier.fillMaxSize().background(Color.Green))
            }
        }.use { scene ->
            scene.render(0L).use { frame ->
                val pixels = frame.toComposeImageBitmap().toPixelMap()
                assertTrue(pixels[50, 0].red in 0.4f..0.45f)
                assertTrue(pixels[50, 10].red in 0.18f..0.25f)
                assertEquals(Color.Green, pixels[50, 20])
                assertEquals(Color.Green, pixels[50, 179])
                assertTrue(pixels[50, 189].blue in 0.18f..0.25f)
                assertTrue(pixels[50, 199].blue in 0.4f..0.45f)
            }
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun navigationContinuesTheComposerTintOverTheWallpaper() = runBlocking {
        val state = AppState(false)
        val image = BufferedImage(360, 780, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            color = java.awt.Color.GREEN
            fillRect(0, 0, image.width, image.height)
            dispose()
        }
        val picture = LibraryImage.Bytes(ByteArrayOutputStream().apply { ImageIO.write(image, "png", this) }.toByteArray())
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(picture).build())
        state.art.setWall(state.current, Wallpaper(picture, WallpaperStyle(0f, bottom = EdgeGradient(Color.Blue.toArgb(), .5f))))
        val insets = object : PlatformWindowInsets {
            override val systemBars = PlatformInsets(getBottom = { 24 })
        }
        ImageComposeScene(360, 780) {
            CompositionLocalProvider(LocalLibraryImages provides loader, LocalPlatformWindowInsets provides insets) {
                AppContent(state, false) {}
            }
        }.use { scene ->
            repeat(10) { scene.render(it * 16_666_667L).close() }
            scene.render(200_000_000L).use { frame ->
                val pixels = frame.toComposeImageBitmap().toPixelMap()
                for ((y, blue) in listOf(730 to .45f, 779 to .5f)) {
                    val color = pixels[4, y]
                    assertTrue(color.red < .05f && kotlin.math.abs(color.blue - blue) < .02f &&
                        kotlin.math.abs(color.green - (1f - blue)) < .02f, "$y: $color")
                }
            }
            state.tab = Tab.Settings
            scene.render(220_000_000L).close()
            scene.render(620_000_000L).use { frame ->
                assertTrue(frame.toComposeImageBitmap().toPixelMap()[4, 779].red > .9f)
            }
        }
        loader.shutdown()
    }

    @Test
    fun generationReturnsToTheSameWallpaperScope() {
        val state = AppState(false)
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        val generating = mutableStateOf(false)
        val edit = WallpaperEdit(state.art, state.current)
        ImageComposeScene(360, 780) {
            CompositionLocalProvider(LocalLibraryImages provides loader) {
                LuminaTheme(false) {
                    Column(Modifier.fillMaxSize().background(Color.White).padding(18.dp)) {
                        WallpaperPanel(state, edit, generating.value, { generating.value = it }) {}
                    }
                }
            }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) { scene.render(time).close(); time += 16_666_667L }
            fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            fun text(label: String) = nodes().filter { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
            }
            settle()
            for (label in listOf("渐变与应用范围", "仅设置当前会话背景", "生成")) {
                assertTrue(text(label).single().config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            assertTrue(text("对话背景").isEmpty())
            for (label in listOf("生成背景", "画面描述", "底图", "参考图")) assertEquals(1, text(label).size, label)
            assertTrue(nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("返回") == true }
                .config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertEquals(1, text("仅当前会话").size)
            assertEquals(1, text("对话背景").size)
        }
        loader.shutdown()
    }

    @Test
    fun previewKeepsTheDraftUntilLeavingWallpaperSettings() {
        val state = AppState(false)
        val chat = state.current
        val loader = libraryImageLoader(PlatformContext.INSTANCE)
        state.showNav = true
        state.panel = Panel.Options
        ImageComposeScene(360, 780) {
            CompositionLocalProvider(LocalLibraryImages provides loader) { AppContent(state, false) {} }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(30) { scene.render(time).close(); time += 16_666_667L }
            fun navigationVisible() = scene.semanticsOwners.first().getAllSemanticsNodes(mergingEnabled = true).any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(Tab.Sessions.label) == true
            }
            fun find(label: String) = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.last {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true ||
                        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
                }
            fun click(label: String) {
                assertTrue(find(label).config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            settle()
            click("对话背景")
            click("渐变与应用范围")
            click("黑暗")
            click("预览")
            assertNull(state.art.wallpaper(chat, role = true))
            assertEquals(Panel.Wallpaper, state.panel)
            assertFalse(navigationVisible())
            click("返回背景设置")
            assertTrue(navigationVisible())
            click("仅设置当前会话背景")
            assertNull(state.art.wallpaper(chat))
            click("返回")
            assertEquals(Panel.Options, state.panel)
            assertEquals(true, state.art.wallpaper(chat)?.style?.dark)
            assertNull(state.art.wallpaper(chat, role = true))

            click("对话背景")
            click("渐变与应用范围")
            click("明亮")
            fun touch(type: PointerEventType, y: Float) {
                scene.sendPointerEvent(type, Offset(180f, y), timeMillis = time / 1_000_000, type = PointerType.Touch)
                scene.render(time).close()
                time += 16_666_667L
            }
            val title = find("对话背景").boundsInWindow.center.y
            touch(PointerEventType.Press, title)
            touch(PointerEventType.Move, title + 50f)
            touch(PointerEventType.Move, 750f)
            touch(PointerEventType.Release, 750f)
            settle()
            assertNull(state.panel)
            assertEquals(false, state.art.wallpaper(chat)?.style?.dark)
            assertNull(state.art.wallpaper(chat, role = true))
        }
        loader.shutdown()
    }

    @Test
    fun wallpaperDefaultsToRoleAndCanOverrideAndResetOneChat() {
        val state = AppState(false)
        val chat = state.current
        val style = WallpaperStyle(top = EdgeGradient(Color.Black.toArgb()), bottom = EdgeGradient(), blur = .6f)
        val draft = mutableStateOf(WallpaperEdit(state.art, chat).apply { wall = Wallpaper(null, style) })
        ImageComposeScene(360, 640) {
            Column { WallpaperActions(draft.value) { draft.value.save() } }
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(24) { scene.render(time).close(); time += 16_666_667L }
            fun nodes(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
                .filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
            fun toggle(label: String) {
                assertTrue(nodes(label).single().config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            settle()
            assertEquals(1, nodes("重置").size)
            assertTrue(nodes("顶栏渐变").isEmpty())
            assertTrue(nodes("仅设置当前会话背景").isEmpty())
            toggle("预览")
            assertTrue(draft.value.previewing)
            assertNull(state.art.wallpaper(chat, true))
            draft.value.save()
            draft.value = WallpaperEdit(state.art, chat)
            settle()
            assertEquals(style, state.art.wallpaper(chat, true)?.style)
            assertNull(state.art.wallpaper(chat))
            toggle("渐变与应用范围")
            assertEquals(2, nodes("100%").size)
            assertTrue(nodes("提示样式").isEmpty())
            draft.value.wall = draft.value.wall.withPicture(LibraryImage.Bytes(byteArrayOf(1)))
            settle()
            assertTrue(nodes("深色毛玻璃").single().config[SemanticsProperties.Selected])
            toggle("浅色毛玻璃")
            assertEquals(HintStyle.Light, draft.value.wall.style.hintStyle)
            toggle("白字阴影")
            assertEquals(HintStyle.Shadow, draft.value.wall.style.hintStyle)
            assertTrue(nodes("默认").last().config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertEquals(HintStyle.Default, draft.value.wall.style.hintStyle)
            assertEquals(.6f, draft.value.wall.style.blur)
            draft.value.wall = Wallpaper(null, style)
            settle()
            assertTrue(nodes("提示样式").isEmpty())
            toggle("顶栏渐变")
            assertEquals(1, nodes("模糊").size)
            assertEquals(1, nodes("自定义颜色").size)
            toggle("输入框渐变")
            assertTrue(nodes("自定义颜色").isEmpty())
            assertEquals(1, nodes("手动").size)
            toggle("输入框渐变")
            assertTrue(nodes("手动").isEmpty())
            toggle("明亮")
            assertEquals(false, draft.value.wall.style.dark)
            toggle("默认")
            assertEquals(style, draft.value.wall.style)
            toggle("黑暗")
            toggle("仅设置当前会话背景")
            toggle("渐变与应用范围")
            assertEquals(1, nodes("仅当前会话").size)
            draft.value.save()
            draft.value = WallpaperEdit(state.art, chat)
            settle()
            assertTrue(draft.value.chatOnly)
            assertEquals(style.copy(dark = true), state.art.wallpaper(chat)?.style)
            toggle("重置")
            assertNull(state.art.wallpaper(chat))
            assertEquals(style, state.art.wallpaper(chat, true)?.style)
            draft.value = WallpaperEdit(state.art, chat)
            settle()
            assertFalse(draft.value.chatOnly)
            toggle("重置")
            assertNull(state.art.wallpaper(chat, true))
        }
    }

    @Test
    fun statusIconsAccountForTheWallpaperAndShade() {
        val translucent = Color.White.copy(alpha = .2f)
        assertTrue(lightStatusIcons(translucent, Color.Black, 0f, Color.White))
        assertFalse(lightStatusIcons(translucent, Color.Black, .8f, Color.White))
        assertFalse(lightStatusIcons(Color.White, null, 0f, Color.Black))
    }

    @Test
    fun statusIconsFollowChangesAndResetOutsideChat() {
        val state = AppState(false)
        var light: Boolean? = null
        fun setTop(color: Color) {
            state.art.setWall(state.current, Wallpaper(null, WallpaperStyle(top = EdgeGradient(color.toArgb()))))
        }
        setTop(Color.Black)
        ImageComposeScene(360, 780) {
            AppContent(state, false, onStatusBarIconsChanged = { light = it }) {}
        }.use { scene ->
            var time = 0L
            fun settle() = repeat(4) { scene.render(time).close(); time += 16_666_667L }
            settle()
            assertEquals(true, light)
            state.art.setWall(state.current, Wallpaper(null, WallpaperStyle(dark = true)))
            settle()
            assertEquals(true, light)
            scene.render(time).use { frame ->
                val pixels = frame.toComposeImageBitmap().toPixelMap()
                for (y in listOf(2, 400, 779)) assertEquals(Color.Black, pixels[4, y])
            }
            setTop(Color.White)
            settle()
            assertEquals(false, light)
            state.tab = Tab.Settings
            settle()
            assertNull(light)
        }
    }

    @Test
    fun changingThePictureResetsBothGradientsAndKeepsTheShade() {
        val manual = WallpaperStyle(.6f, EdgeGradient(-1, .4f), EdgeGradient(Color.Black.toArgb()))
        val wall = Wallpaper(LibraryImage.Bytes(byteArrayOf(1)), manual)
        val changed = wall.withPicture(LibraryImage.Bytes(byteArrayOf(2)))
        assertEquals(WallpaperStyle(.6f, EdgeGradient(), EdgeGradient()), changed.style)
        assertEquals(Wallpaper(null, WallpaperStyle(.6f)), wall.withPicture(null))
        assertEquals(Wallpaper(null, WallpaperStyle(.6f)), changed.withPicture(null))
    }

    @Test
    fun blurIsSavedIndependentlyOfGradientColors() {
        val style = WallpaperStyle(topBlur = .6f, bottomBlur = 0f)
        assertEquals(style, WallpaperStyle.read(style.payload()))
        val transparent = style.copy(top = EdgeGradient(opacity = 0f))
        assertEquals(transparent, WallpaperStyle.read(transparent.payload()))
        assertEquals(1f, WallpaperStyle.read("""{"shade":0.35,"top":{"opacity":0}}""").topBlur)
    }

    @Test
    fun oldBackgroundsKeepOnlyTheShade() {
        assertEquals(WallpaperStyle(.35f), WallpaperStyle.read("0.35"))
        assertFailsWith<IllegalArgumentException> {
            WallpaperStyle.read("""{"shade":0.35,"top":{"opacity":1.1}}""")
        }
    }
}
