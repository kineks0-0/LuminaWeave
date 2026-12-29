package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.domain.display.*
import io.github.kineks0_0.luminaweave.ui.components.MessageViewport
import io.github.kineks0_0.luminaweave.ui.components.bubbleBounds

internal fun Color.contrast(other: Color): Float {
    val a = luminance() + .05f
    val b = other.luminance() + .05f
    return maxOf(a, b) / minOf(a, b)
}

internal fun Color.foreground(): Color = when {
    contrast(Palette.Gray950) >= 4.5f -> Palette.Gray950
    contrast(Color.White) >= 4.5f -> Color.White
    else -> Color.Black
}

private val DefaultChatBlue = Color(0xff3267cb)

internal class StyleColors(val settings: AppearanceSettings, val night: Boolean) {
    private val custom = settings.overrides(night)
    private val base = if (night) Color.Black else Color(0xfffcfcfc)
    private val seed = settings.seed.takeIf { it != 0 }?.let { Color(it) }
    private fun tint(original: Color, amount: Float) = seed?.let { lerp(original, it, amount) } ?: original
    private fun chosen(key: Paint, fallback: Color) = custom[key]?.let { Color(it) } ?: fallback

    val page = chosen(Paint.Page, tint(base, if (night) .11f else .045f))
    val panel = chosen(Paint.Panel, tint(if (night) Color(0xff171717) else Color.White, .065f))
    val ink = page.foreground()
    val button = chosen(Paint.Button, seed?.let { if (night) lerp(it, Color.White, .36f) else it } ?: ink)
    val send = chosen(Paint.Send, if (seed == null && Paint.Button !in custom) DefaultChatBlue else button)
    val sendIcon = chosen(Paint.SendIcon, send.foreground())
    val soft = tint(if (night) Color(0xff2c2c2c) else Palette.Gray100, .12f)
    val selection = chosen(Paint.Selection, if (seed == null) soft else lerp(panel, seed, if (night) .48f else .32f))
    val selected = seed != null || Paint.Selection in custom
    val composer = panel
    val reasoningSurface = tint(if (night) Color(0xff303030) else Color.White, .05f)
    val quiet = tint(if (night) Color(0xff212121) else Palette.Gray50, .06f)

    fun bubble(user: Boolean) = if (user) {
        chosen(Paint.Mine, if (seed == null) DefaultChatBlue else tint(soft, .10f))
    } else chosen(Paint.Reply, quiet)
    fun fill(user: Boolean): Color {
        val spec = settings.bubble(user)
        return if (spec.enabled) bubble(user).copy(alpha = spec.opacity / 100f) else Color.Transparent
    }
    fun background(user: Boolean) = fill(user).compositeOver(page)
    fun text(user: Boolean) = chosen(if (user) Paint.MyText else Paint.ReplyText, background(user).foreground())

    operator fun get(role: Paint) = when (role) {
        Paint.Page -> page
        Paint.Panel -> panel
        Paint.Button -> button
        Paint.Selection -> selection
        Paint.Send -> send
        Paint.SendIcon -> sendIcon
        Paint.Mine, Paint.Reply -> bubble(role == Paint.Mine)
        Paint.MyText, Paint.ReplyText -> text(role == Paint.MyText)
    }

    fun message(user: Boolean): TextStyle {
        val type = settings.type(user)
        val sourceUser = user != settings.follows(user)
        val height = when {
            type.heightPercent != 0 -> type.size * type.heightPercent / 100f
            sourceUser -> type.size * 1.5f
            else -> type.size * 5f / 3f
        }
        return TypeScale.Large.copy(color = text(user), fontSize = type.size.sp, lineHeight = height.sp,
            letterSpacing = if (type.spacingQuarters == 0) TypeScale.Large.letterSpacing else (type.spacingQuarters / 4f).sp)
    }
}

internal val LocalStyles = compositionLocalOf { StyleColors(AppearanceSettings(), false) }
internal val ChatStyles @Composable get() = LocalStyles.current.settings
internal val SendColor @Composable get() = LocalStyles.current.send
internal val OnSend @Composable get() = LocalStyles.current.sendIcon
internal val SelectionColor @Composable get() = LocalStyles.current.selection
internal val ComposerInk @Composable get() = ComposerSurface.foreground()
internal val AppearanceSettings.wrapReply get() = wrapWeb && reply.enabled

internal fun Modifier.bubbleWidth(spec: Bubble, user: Boolean): Modifier {
    if (!spec.enabled) return if (user) this else padding(horizontal = 4.dp)
    val base = if (spec.width == 0) widthIn(max = 480.dp).fillMaxWidth(.83f) else fillMaxWidth(spec.width / 100f)
    return base.wrapContentWidth(if (user) Alignment.End else Alignment.Start)
}

@Composable
internal fun Modifier.replyBubble(viewport: MessageViewport? = null): Modifier {
    val spec = ChatStyles.reply
    val base = bubbleWidth(spec, false)
    if (!spec.enabled) return base
    val background = if (viewport != null) base.bubbleBounds(viewport)
        else base.background(LocalStyles.current.fill(false), RoundedCornerShape(spec.radius.dp))
    return background.padding(horizontal = spec.horizontal.dp, vertical = spec.vertical.dp)
}

internal val WebReplyInset = Spacing.Xs.size

@Composable
internal fun Modifier.webReply(viewport: MessageViewport? = null) =
    if (ChatStyles.wrapReply) replyBubble(viewport) else padding(horizontal = WebReplyInset)

// 网页前后的正文也参与整条回复的高度占位，单改颜色时继续复用快照。
internal fun AppearanceSettings.webLayout(): String {
    val type = type(false)
    if (!reply.enabled && type == Typesetting() && !follows(false)) return ""
    val bounds = if (reply.enabled) "${reply.width}/${reply.horizontal}/${reply.vertical}/$wrapWeb" else ""
    return "/$bounds/${type.size}/${type.heightPercent}/${type.spacingQuarters}/${type.paragraph}/${follows(false)}"
}
