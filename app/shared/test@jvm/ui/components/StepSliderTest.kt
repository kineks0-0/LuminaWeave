package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import kotlin.test.*

@OptIn(InternalComposeUiApi::class)
class StepSliderTest {
    @Test
    fun clickDragKeysAndAccessibilityUseTheSameStops() {
        var labels by mutableStateOf(listOf("无", "自动", "低", "中", "高", "极高"))
        var index by mutableIntStateOf(-1)
        ImageComposeScene(344, 48) {
            StepSlider("强度", labels, index) { index = it }
        }.use { scene ->
            var time = 0L
            fun frame() {
                time += 16
                scene.render(time * 1_000_000).close()
            }
            fun pointer(type: PointerEventType, x: Float) {
                scene.sendPointerEvent(type, Offset(x, 24f), timeMillis = time, type = PointerType.Mouse,
                    buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release),
                    button = if (type == PointerEventType.Move) null else PointerButton.Primary)
                frame()
            }
            fun click(x: Float) {
                pointer(PointerEventType.Press, x)
                pointer(PointerEventType.Release, x)
            }
            fun slider() = scene.semanticsOwners.single().getAllSemanticsNodes(true)
                .single { it.config.contains(SemanticsActions.SetProgress) }.config
            frame()
            click(4f)
            assertEquals(0, index)
            click(262f)
            assertEquals("高", slider()[SemanticsProperties.StateDescription])
            pointer(PointerEventType.Press, 262f)
            pointer(PointerEventType.Move, 208f)
            pointer(PointerEventType.Move, 82f)
            pointer(PointerEventType.Release, 82f)
            assertEquals(1, index)
            labels = listOf("无", "低", "高", "Max")
            frame()
            click(340f)
            assertEquals(3, index)
            assertEquals(2, slider()[SemanticsProperties.ProgressBarRangeInfo].steps)
            assertTrue(slider()[SemanticsActions.RequestFocus].action!!.invoke())
            scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown))
            frame()
            assertEquals(2, index)
            assertTrue(slider()[SemanticsActions.SetProgress].action!!.invoke(0f))
            frame()
            assertEquals("无", slider()[SemanticsProperties.StateDescription])
            labels = listOf("无", "自动")
            frame()
            assertTrue(slider()[SemanticsActions.RequestFocus].action!!.invoke())
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            frame()
            assertEquals("自动", slider()[SemanticsProperties.StateDescription])
        }
    }
}
