package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import io.github.kineks0_0.luminaweave.app.SendAnimation
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.painterResource
import kotlin.math.PI
import kotlin.math.sin

private class Entrance(
    val id: Int, val style: SendAnimation, val origin: Rect, val field: Rect, val send: Rect, val options: Offset?
) {
    val progress = Animatable(0f)
    val compression = Animatable(-.06f)
    var target by mutableStateOf(Offset.Zero)
    var layer by mutableStateOf<GraphicsLayer?>(null)
}

private class SendMotion(val flying: Boolean) {
    var send = Rect.Zero
    var options: Offset? = null
    var bar = Rect.Zero
    var field = Rect.Zero
    var entrance by mutableStateOf<Entrance?>(null)
}

private val LocalSendMotion = staticCompositionLocalOf<SendMotion?> { null }

@Composable
internal fun SendAnimationHost(style: SendAnimation, content: @Composable ((Int) -> Unit) -> Unit) {
    val motion = remember(style) { SendMotion(style == SendAnimation.Fly) }
    val scale = LocalMotionScale.current
    val entrance = motion.entrance
    LaunchedEffect(entrance) {
        if (entrance == null) return@LaunchedEffect
        val flying = entrance.style == SendAnimation.Fly
        val duration = if (flying) 260 else TransitionMillis
        entrance.progress.animateTo(1f, tween(duration * scale, easing = MotionEasing))
        if (flying) {
            // 落点固定后，气泡再回弹复原。
            entrance.compression.animateTo(0f, keyframes {
                durationMillis = 150 * scale
                -.06f at 0 using MotionEasing
                .015f at 85 * scale using MotionEasing
            })
        }
        motion.entrance = null
    }
    CompositionLocalProvider(LocalSendMotion provides motion) {
        val sent: (Int) -> Unit = { id ->
            if (scale > 0) motion.entrance = Entrance(id, style, motion.bar, motion.field, motion.send, motion.options)
        }
        if (!motion.flying) return@CompositionLocalProvider content(sent)
        // 只有飞出的气泡需要越过列表和输入栏，聊天页本身按普通布局测量。
        var origin by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.onPlaced { origin = it.positionInRoot() }.drawWithContent {
            drawContent()
            val layer = entrance?.layer ?: return@drawWithContent
            val offset = entrance.target - origin
            translate(offset.x, offset.y) { drawLayer(layer) }
        }) { content(sent) }
    }
}

@Composable
internal fun Modifier.sendTextOrigin(): Modifier {
    val motion = LocalSendMotion.current
    if (motion?.flying != true) return this
    return onPlaced { motion.field = Rect(it.positionInRoot(), it.size.toSize()) }
}

@Composable
internal fun Modifier.sendButtonOrigin(): Modifier {
    val motion = LocalSendMotion.current
    if (motion?.flying != true) return this
    return onPlaced { motion.send = Rect(it.positionInRoot(), it.size.toSize()) }
}

@Composable
internal fun Modifier.optionsOrigin(): Modifier {
    val motion = LocalSendMotion.current
    if (motion?.flying != true) return this
    DisposableEffect(motion) { onDispose { motion.options = null } }
    return onPlaced { motion.options = it.positionInRoot() + it.size.toSize().center }
}

@Composable
internal fun Modifier.sendBarOrigin(): Modifier {
    val motion = LocalSendMotion.current
    if (motion?.flying != true) return this
    val bar = onPlaced { motion.bar = Rect(it.positionInRoot(), it.size.toSize()) }
    val entry = motion.entrance ?: return bar
    return bar.graphicsLayer {
        alpha = ((entry.progress.value - .35f) * 3).coerceIn(0f, 1f)
    }
}

@Composable
internal fun Modifier.userBubble(id: Int): Modifier {
    val motion = LocalSendMotion.current
    val entry = motion?.entrance?.takeIf { it.id == id }
    val spec = ChatStyles.mine
    val base = bubbleWidth(spec, true)
    val color = LocalStyles.current.fill(true)
    val radiusDp = if (spec.enabled) spec.radius.dp else 0.dp
    val horizontal = if (spec.enabled) spec.horizontal.dp else 0.dp
    val vertical = if (spec.enabled) spec.vertical.dp else 0.dp
    val shape = RoundedCornerShape(radiusDp)
    val bubble = when (entry?.style) {
        null -> base.background(color, shape)
        SendAnimation.Rise, SendAnimation.Pop -> base.graphicsLayer {
            val t = entry.progress.value
            alpha = t
            translationY = 14.dp.toPx() * (1f - t)
            if (entry.style == SendAnimation.Pop) {
                transformOrigin = TransformOrigin(.9f, 1f)
                scaleX = 1f - .035f * (1f - t)
                scaleY = if (t < .75f) 1.08f - .12f * t else 1f - .04f * (1f - t)
            }
        }.background(color, shape)
        SendAnimation.Fly -> {
            val layer = rememberGraphicsLayer()
            DisposableEffect(entry, layer) {
                entry.layer = layer
                onDispose { entry.layer = null }
            }
            val start = entry.origin
            val source = ComposerSurface
            val button = SendColor
            val send = painterResource(AppIcons.Send)
            val options = painterResource(AppIcons.ChatOptions)
            val arrowTint = ColorFilter.tint(OnSend)
            val optionsTint = ColorFilter.tint(ComposerInk)
            base.onPlaced { entry.target = it.positionInRoot() }
                .drawWithContent { layer.record { this@drawWithContent.drawContent() } }
                .graphicsLayer {
                    val t = entry.progress.value
                    val remaining = 1f - t
                    val stretch = if (t < .82f) .07f * sin(PI * t / .82f).toFloat()
                        else entry.compression.value * ((t - .82f) / .18f)
                    val bounds = lerp(start.size, size, t)
                    transformOrigin = TransformOrigin(bounds.width / (2 * size.width), 1f - bounds.height / (2 * size.height))
                    scaleX = 1f - stretch * .5f
                    scaleY = 1f + stretch * minOf(1f, 140.dp.toPx() / bounds.height)
                    translationX = (start.left - entry.target.x) * remaining
                    translationY = (start.bottom - size.height - entry.target.y) * remaining
                }.drawWithContent {
                    val t = entry.progress.value
                    val bounds = lerp(start.size, size, t)
                    val top = size.height - bounds.height
                    val radius = ComposerRadius.toPx() * (1 - t) + radiusDp.toPx() * t
                    drawRoundRect(lerpColor(source, color, t), Offset(0f, top), bounds, CornerRadius(radius))

                    // 新输入栏可以切换为停止按钮，飞出的箭头独立淡出。
                    val field = entry.field
                    if (t < .35f) {
                        val alpha = 1f - t / .35f
                        val center = Offset(bounds.width - (start.right - entry.send.center.x),
                            size.height - (start.bottom - entry.send.center.y))
                        drawCircle(button, entry.send.width / 2, center, alpha)
                        val arrow = 27.dp.toPx()
                        translate(center.x - arrow / 2, center.y - arrow / 2) {
                            with(send) { draw(Size(arrow, arrow), alpha, arrowTint) }
                        }
                        entry.options?.let {
                            val icon = 25.dp.toPx()
                            translate(it.x - start.left - icon / 2, size.height - (start.bottom - it.y) - icon / 2) {
                                with(options) { draw(Size(icon, icon), alpha, optionsTint) }
                            }
                        }
                    }
                    val x = (field.left - start.left - horizontal.toPx()) * (1 - t)
                    val y = (field.bottom - start.bottom + vertical.toPx()) * (1 - t)
                    clipRect(top = top, right = bounds.width) {
                        translate(x, y) { this@drawWithContent.drawContent() }
                    }
                }
        }
    }
    return bubble.padding(horizontal = horizontal, vertical = vertical)
}
