package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.SampleGroup
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay

private enum class DemoStep(val label: String, val duration: Int) {
    Press("按压", PressMillis), Release("回弹", FeedbackMillis), Switch("切换", TransitionMillis),
    Collapse("收起", TransitionMillis), Expand("展开", TransitionMillis)
}

@Composable
internal fun MotionSamples(active: Boolean) {
    var slow by remember { mutableStateOf(false) }
    var replay by remember { mutableIntStateOf(0) }
    var manual by remember { mutableStateOf<DemoStep?>(null) }
    var current by remember { mutableStateOf(DemoStep.Press) }
    var pinned by remember { mutableStateOf(false) }
    var greeting by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(true) }
    val button = remember { MutableInteractionSource() }
    val demoPress = remember { PressInteraction.Press(Offset.Unspecified) }
    val time = remember { Animatable(0f) }
    val scale = if (slow) 4 else 1
    fun play(step: DemoStep? = null) {
        manual = step
        replay++
    }
    LaunchedEffect(button) {
        button.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press && interaction !== demoPress) play(DemoStep.Press)
            if (interaction is PressInteraction.Cancel) play(DemoStep.Release)
        }
    }
    LaunchedEffect(active, replay) {
        if (!active) {
            manual = null
            return@LaunchedEffect
        }
        suspend fun animate(step: DemoStep) {
            current = step
            time.snapTo(0f)
            time.animateTo(1f, tween(step.duration * scale, easing = LinearEasing))
        }
        manual?.let {
            animate(it)
            return@LaunchedEffect
        }
        delay(200)
        button.emit(demoPress)
        try {
            animate(DemoStep.Press)
        } finally {
            button.tryEmit(PressInteraction.Release(demoPress))
        }
        pinned = !pinned
        animate(DemoStep.Release)
        delay(220)
        expanded = true
        greeting = !greeting
        animate(DemoStep.Switch)
        delay(320)
        expanded = false
        animate(DemoStep.Collapse)
        delay(220)
        expanded = true
        animate(DemoStep.Expand)
    }

    SampleGroup("组件预览", "${current.label} · ${current.duration} ms") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
            SegmentedTabs(if (slow) 1 else 0, 2f, Modifier.weight(1f)) {
                SegmentTab("原速", !slow) { slow = false; play() }
                SegmentTab("0.25×", slow) { slow = true; play() }
            }
            PrimaryButton({ play() }, Modifier.height(TouchTarget), contentPadding = PaddingValues(horizontal = RowPadding)) {
                Glyph(AppIcons.Retry, size = IconSizes.Compact, tint = OnInk)
                Spacer(Modifier.width(Spacing.Xs.size))
                Text("重播", style = TypeScale.Label)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = RowPadding))
        CompositionLocalProvider(LocalMotionScale provides scale) {
            MotionRow("按压与回弹", "$PressMillis/$FeedbackMillis ms") {
                PrimaryButton({
                    pinned = !pinned
                    play(DemoStep.Release)
                }, Modifier.fillMaxWidth().height(TouchTarget), contentPadding = PaddingValues(horizontal = RowPadding),
                    interactionSource = button) {
                    Glyph(if (pinned) AppIcons.Check else AppIcons.Pin,
                        size = IconSizes.Compact, tint = OnInk)
                    Spacer(Modifier.width(Spacing.Sm.size))
                    Text(if (pinned) "已置顶" else "置顶", style = TypeScale.Label)
                }
            }
            MotionRow("分段切换", "$TransitionMillis ms") {
                SegmentedTabs(if (greeting) 1 else 0, 2f) {
                    for (showGreeting in listOf(false, true)) {
                        SegmentTab(if (showGreeting) "开场白" else "简介", greeting == showGreeting) {
                            greeting = showGreeting
                            expanded = true
                            play(DemoStep.Switch)
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = Spacing.Sm.size))
            val role = Role.Assistant
            MotionRow("旋转与展开", "$FeedbackMillis/$TransitionMillis ms", Modifier.clickable {
                expanded = !expanded
                play(if (expanded) DemoStep.Expand else DemoStep.Collapse)
            }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    Portrait(role, Modifier.size(Spacing.Section.size).clip(CircleShape))
                    Text(role.title, Modifier.weight(1f), style = RowTextStyle)
                    DisclosureArrow(expanded, size = IconSizes.Default)
                }
            }
            Expandable(expanded) {
                FadeThrough(greeting) { opening ->
                    Text(if (opening) role.opening else role.bio,
                        Modifier.fillMaxWidth().background(Quiet, RoundedCornerShape(PreviewRadius)).padding(RowPadding),
                        style = SummaryTextStyle)
                }
            }
        }
    }
    SampleGroup("缓动曲线", "FastOutSlowIn") {
        val grid = Soft
        val curve = Ink
        Canvas(Modifier.fillMaxWidth().padding(vertical = RowPadding, horizontal = 6.dp).height(98.dp)) {
            fun point(t: Float) = Offset(t * size.width, (1 - MotionEasing.transform(t)) * size.height)
            for (i in 0..4) {
                val x = size.width * i / 4
                val y = size.height * i / 4
                drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            val path = Path().apply {
                moveTo(0f, size.height)
                for (i in 1..80) {
                    val p = point(i / 80f)
                    lineTo(p.x, p.y)
                }
            }
            drawPath(path, curve, style = Stroke(2.dp.toPx()))
            drawCircle(curve, 6.dp.toPx(), point(time.value))
        }
    }
}

@Composable
private fun MotionRow(title: String, duration: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = ToolbarHeight), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TypeScale.Label)
            Text(duration, style = NoteTextStyle)
        }
        Box(Modifier.weight(1.25f)) { content() }
    }
}
