package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.io.ByteArrayOutputStream
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.*

class AvatarCropTest {
    @Test
    fun squareStaysInsidePortraitAndLandscape() {
        assertEquals(IntRect(0, 50, 100, 150), avatarBounds(100, 200, 1f, Offset(50f, 100f)))
        assertEquals(IntRect(150, 0, 200, 50), avatarBounds(200, 100, 2f, Offset(300f, -10f)))
        assertEquals(IntRect(0, 150, 50, 200), avatarBounds(100, 200, 2f, Offset(-10f, 300f)))
    }

    @Test
    fun pngContainsExactlyThePreviewPixels() {
        val source = BufferedImage(8, 6, BufferedImage.TYPE_INT_ARGB)
        for (x in 0..7) for (y in 0..5) source.setRGB(x, y, 0xff000000.toInt() + x * 256 + y)
        val crop = avatarBounds(8, 6, 2f, Offset(6.5f, 4.5f))
        val result = ImageIO.read(source.toComposeImageBitmap().avatarPng(crop).inputStream())
        assertEquals(3, result.width)
        assertEquals(3, result.height)
        for (x in 0..2) for (y in 0..2) assertEquals(source.getRGB(x + 5, y + 3), result.getRGB(x, y))
    }

    @Test
    fun pinchKeepsThePixelUnderTheFingersAndClampsToEdges() {
        val image = IntSize(400, 600)
        val center = Offset(200f, 300f)
        val anchor = Offset(.25f, -.25f)
        val pan = Offset(.125f, 0f)
        val moved = cropCenter(image, center, 1f, 2f, anchor, pan)
        assertEquals(center + anchor * 400f, moved + (anchor + pan) * 200f)
        assertEquals(Offset(100f, 500f), cropCenter(image, moved, 2f, 2f, pan = Offset(2f, -2f)))
    }

    @Test
    fun sampledPreviewExportsTheOriginalRegion() {
        val source = BufferedImage(24, 36, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 24) for (y in 0 until 36) source.setRGB(x, y, x * 256 + y)
        val original = ByteArrayOutputStream().apply { ImageIO.write(source, "png", this) }.toByteArray()
        val preview = BufferedImage(8, 12, BufferedImage.TYPE_INT_RGB).toComposeImageBitmap()
        val result = ImageIO.read(preview.avatarPng(IntRect(4, 3, 8, 7), original).inputStream())
        assertEquals(12, result.width)
        assertEquals(12, result.height)
        for (x in 0..11) for (y in 0..11) assertEquals(source.getRGB(x + 12, y + 9), result.getRGB(x, y))
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun doubleTapAnimatesTwoZoomStepsAndRestoresTheInitialCrop() {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB).toComposeImageBitmap()
        var result: IntRect? = null
        ImageComposeScene(360, 720) {
            LuminaTheme(false) { AvatarCrop(image, {}, fullscreen = true) { result = it } }
        }.use { scene ->
            var time = 0L
            fun frame() {
                Snapshot.sendApplyNotifications()
                scene.render(time * 1_000_000L).close()
            }
            fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
            frame()
            val area = nodes().single { SemanticsActions.CustomActions in it.config }.boundsInRoot
            val point = area.center + Offset(area.width * .23f, 0f)
            fun doubleTap() {
                repeat(2) {
                    for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                        time += 60
                        scene.sendPointerEvent(type, point, timeMillis = time, type = PointerType.Mouse,
                            buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press),
                            button = PointerButton.Primary)
                        frame()
                    }
                }
            }
            fun advance(frames: Int) {
                repeat(frames) {
                    time += 16
                    frame()
                }
            }
            fun slider() = nodes().single { SemanticsActions.SetProgress in it.config }.config
            fun zoom() = slider()[SemanticsProperties.ProgressBarRangeInfo].current
            fun finalCrop(): IntRect {
                advance(20)
                assertTrue(nodes().single { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "完成" } == true }
                    .config[SemanticsActions.OnClick].action!!.invoke())
                return checkNotNull(result)
            }
            doubleTap()
            advance(6)
            assertTrue(zoom() > 1f && zoom() < 2f)
            assertEquals(IntRect(75, 50, 175, 150), finalCrop())
            doubleTap()
            assertEquals(IntRect(100, 67, 167, 134), finalCrop())
            doubleTap()
            advance(6)
            assertTrue(zoom() > 1f && zoom() < 3f)
            assertEquals(IntRect(0, 0, 200, 200), finalCrop())

            doubleTap()
            advance(4)
            assertTrue(slider()[SemanticsActions.SetProgress].action!!.invoke(1.5f))
            advance(20)
            assertEquals(1.5f, zoom())
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun fullscreenCropKeepsZoomAcrossRotationUntilReset() {
        val image = BufferedImage(120, 200, BufferedImage.TYPE_INT_ARGB).toComposeImageBitmap()
        val results = mutableListOf<IntRect?>()
        var cancelled = false
        ImageComposeScene(360, 720) {
            LuminaTheme(false) { AvatarCrop(image, { cancelled = true }, fullscreen = true) { results.add(it) } }
        }.use { scene ->
            fun click(label: String) {
                val node = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                    .single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
                assertTrue(node.config[SemanticsActions.OnClick].action!!())
            }
            scene.render(0L).close()
            click("取消")
            assertTrue(cancelled)
            assertTrue(results.isEmpty())
            click("使用原图")
            assertNull(results.single())
            val slider = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { SemanticsActions.SetProgress in it.config }
            assertTrue(slider.config[SemanticsActions.SetProgress].action!!(2f))
            Snapshot.sendApplyNotifications()
            scene.render(16_666_667L).close()
            click("完成")
            assertEquals(IntRect(30, 70, 90, 130), results.last())
            val actions = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { SemanticsActions.CustomActions in it.config }.config[SemanticsActions.CustomActions]
            assertTrue(actions.single { it.label == "左移" }.action())
            Snapshot.sendApplyNotifications()
            scene.constraints = Constraints(maxWidth = 720, maxHeight = 360)
            scene.render(25_000_000L).close()
            click("完成")
            assertEquals(IntRect(33, 70, 93, 130), results.last())
            val canvas = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .single { SemanticsActions.CustomActions in it.config }.config
            assertTrue(canvas[SemanticsActions.RequestFocus].action!!.invoke())
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            Snapshot.sendApplyNotifications()
            scene.render(30_000_000L).close()
            click("完成")
            assertEquals(IntRect(32, 70, 92, 130), results.last())
            click("重置")
            Snapshot.sendApplyNotifications()
            repeat(20) { scene.render((it + 3L) * 16_666_667L).close() }
            click("完成")
            assertEquals(IntRect(0, 40, 120, 160), results.last())
        }
    }
}
