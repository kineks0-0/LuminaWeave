package io.github.kineks0_0.luminaweave.ui.settings.appearance

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.display.Paint
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.render.animation.userBubble
import io.github.kineks0_0.luminaweave.ui.render.replyBubble
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsSection
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt

private val swatches = listOf(0xff7355bc, 0xff3267cb, 0xff008479, 0xff558536, 0xffda8029, 0xffc04f72,
    0xff101010, 0xffffffff).map { Color(it) }

private fun Color.hex() = (toArgb() and 0xffffff).toString(16).padStart(6, '0').uppercase()

@Composable
internal fun ColorPage(state: AppState) {
    val current = LocalDarkTheme.current
    var night by remember { mutableStateOf(current) }
    var showChatStyle by remember { mutableStateOf(false) }
    val settings = state.styles
    val colors = remember(settings, night) { StyleColors(settings, night) }
    DetailPage("自定义配色", { state.panel = Panel.Display }, actions = {
        TextButton({
            val roles = interfacePaints + Paint.Send + Paint.SendIcon + bubblePaints
            state.changeStyles(settings.copy(seed = 0, light = settings.light - roles, dark = settings.dark - roles))
        }) { Text("重置") }
    }) {
        SegmentedTabs(if (night) 1 else 0, 2f) {
            SegmentTab("浅色", !night) { night = false }
            SegmentTab("深色", night) { night = true }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
            ColorRow("主题色", settings.seed, if (settings.seed == 0) colors.button else Color(settings.seed), { state.changeStyles(settings.copy(seed = it)) }) {
                PaletteSample(StyleColors(settings.copy(seed = it), night))
            }
            HorizontalDivider()
            SettingsSection("界面配色") {
                TextButton({
                    val keep = settings.overrides(night) - interfacePaints.toSet()
                    state.changeStyles(if (night) settings.copy(dark = keep) else settings.copy(light = keep))
                }) { Text("恢复自动") }
            }
            PaletteSample(colors)
            interfacePaints.forEach { role -> PaintRow(state, colors, role) { PaletteSample(it) } }
            HorizontalDivider(Modifier.padding(vertical = RowPadding))
            ComposerSample(colors, state)
            PaintRow(state, colors, Paint.Send) { ComposerSample(it, state) }
            PaintRow(state, colors, Paint.SendIcon) { ComposerSample(it, state) }
            HorizontalDivider(Modifier.padding(top = RowPadding))
            SettingsSection("气泡颜色")
            BubbleColorSample(colors)
            for (role in bubblePaints) {
                val enabled = settings.bubble(role == Paint.Mine).enabled
                val title = if (enabled) role.label else "${role.label}（已关闭）"
                PaintRow(state, colors, role, title) { BubbleColorSample(it) }
            }
            Row(Modifier.fillMaxWidth().clickable { showChatStyle = true }.heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically) {
                Text("在「聊天外观」中设置气泡开关、圆角和间距", Modifier.weight(1f), style = NoteTextStyle)
                Glyph(AppIcons.ChevronRight, size = IconSizes.Medium, tint = Muted)
            }
        }
    }
    DetailOverlay(Unit.takeIf { showChatStyle }) {
        ChatStylePage(state, night) { showChatStyle = false }
    }
}

private val interfacePaints = listOf(Paint.Page, Paint.Panel, Paint.Button, Paint.Selection)
private val bubblePaints = listOf(Paint.Mine, Paint.Reply)

@Composable
private fun BubbleColorSample(colors: StyleColors) {
    // 关闭气泡时仍可预选颜色，预览不改变聊天中的显示开关。
    val preview = remember(colors) {
        val settings = colors.settings
        StyleColors(settings.copy(mine = settings.mine.copy(enabled = true),
            reply = settings.reply.copy(enabled = true)), colors.night)
    }
    CompositionLocalProvider(LocalStyles provides preview) {
        Column(Modifier.fillMaxWidth().background(preview.page, RoundedCornerShape(PanelRadius))
            .border(1.dp, Soft, RoundedCornerShape(PanelRadius)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("出去走走吗？", Modifier.align(Alignment.End).userBubble(-1), style = preview.message(true))
            Text("好，去看晚霞吧。", Modifier.replyBubble(), style = preview.message(false))
        }
    }
}

@Composable
private fun PaletteSample(colors: StyleColors) {
    Column(Modifier.fillMaxWidth().background(colors.page, RoundedCornerShape(PanelRadius))
        .border(1.dp, Soft, RoundedCornerShape(PanelRadius)).padding(14.dp)) {
        Text("外观与显示", color = colors.ink, style = SubheadingStyle)
        FlowRow(Modifier.padding(top = 12.dp).fillMaxWidth().background(colors.panel, RoundedCornerShape(14.dp))
            .padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, color) in listOf("默认" to colors.panel, "已选" to colors.selection, "完成" to colors.button)) {
                Text(label, Modifier.background(color, CircleShape).padding(horizontal = 13.dp, vertical = 8.dp),
                    color = color.foreground(), style = TypeScale.Label)
            }
        }
    }
}

@Composable
private fun ComposerSample(colors: StyleColors, state: AppState) {
    val compact = state.compactComposer
    Box(Modifier.fillMaxWidth().background(colors.page, RoundedCornerShape(PanelRadius)).padding(10.dp)) {
        Row(Modifier.background(colors.composer, CircleShape).border(1.dp, colors.soft, CircleShape)
            .padding(composerPadding(compact, state.showComposerOptions)),
            verticalAlignment = Alignment.CenterVertically) {
            val ink = colors.composer.foreground()
            if (state.showComposerOptions) Box(Modifier.size(TouchTarget), contentAlignment = Alignment.Center) {
                Glyph(AppIcons.ChatOptions, size = if (compact) 25 else 27, tint = ink)
            }
            Text("说点什么…", Modifier.weight(1f)
                .padding(start = composerTextStart(compact, state.showComposerOptions), end = 8.dp),
                color = ink.copy(alpha = .62f),
                style = RowTextStyle)
            Box(Modifier.size(TouchTarget).padding(if (compact) (TouchTarget - CompactSendSize) / 2 else 0.dp)
                .background(colors.send, CircleShape),
                contentAlignment = Alignment.Center) {
                Glyph(AppIcons.Send, size = 27, tint = colors.sendIcon)
            }
        }
    }
    if (colors.sendIcon.contrast(colors.send) < 3f) {
        Text("发送图标和按钮底色接近，建议恢复自动。", style = NoteTextStyle)
    }
}

@Composable
internal fun PaintRow(
    state: AppState, colors: StyleColors, role: Paint, title: String = role.label,
    enabled: Boolean = true, preview: @Composable (StyleColors) -> Unit
) {
    val settings = colors.settings
    val night = colors.night
    val values = settings.overrides(night)
    fun updated(rgb: Int) = (if (rgb == 0) values - role else values + (role to rgb)).let {
        if (night) settings.copy(dark = it) else settings.copy(light = it)
    }
    ColorRow(title, values[role] ?: 0, colors[role], { state.changeStyles(updated(it)) }, enabled) { candidate ->
        preview(StyleColors(updated(candidate), night))
    }
}

@Composable
internal fun ColorRow(
    title: String, custom: Int, color: Color, save: (Int) -> Unit, enabled: Boolean = true, sample: @Composable (Int) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { open = true }.heightIn(min = ItemHeight),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = RowTextStyle)
        Text(if (custom == 0) "自动" else "#${color.hex()}", style = NoteTextStyle)
        Spacer(Modifier.width(12.dp))
        Swatch(color)
    }
    if (open) {
        var hex by remember { mutableStateOf(color.hex()) }
        val value = hex.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(0xff000000.toInt())
        val rgb = value ?: color.toArgb()
        AlertDialog(onDismissRequest = { open = false }, containerColor = PageSurface, title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    sample(rgb)
                    FlowRow(Modifier.padding(vertical = 8.dp)) {
                        for (choice in swatches) {
                            Box(Modifier.size(44.dp).clip(CircleShape).clickable { hex = choice.hex() }
                                .semantics { contentDescription = "#${choice.hex()}" }, contentAlignment = Alignment.Center) {
                                Swatch(choice)
                                if (choice.toArgb() == value) Glyph(AppIcons.Check, size = 18, tint = choice.foreground())
                            }
                        }
                    }
                    AppTextField(hex, { input ->
                        val next = input.trim().removePrefix("#")
                        if (next.length <= 6 && next.all { it.digitToIntOrNull(16) != null }) hex = next.uppercase()
                    }, Modifier.fillMaxWidth(), label = { Text("十六进制") }, leadingIcon = { Text("#") },
                        trailingIcon = { Swatch(Color(rgb)) }, singleLine = true, isError = value == null)
                    for ((i, channel) in listOf("红", "绿", "蓝").withIndex()) {
                        val shift = 16 - i * 8
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(channel)
                            Slider(sliderState(((rgb shr shift) and 255).toFloat(), 0f..255f), {
                                hex = Color((rgb and (255 shl shift).inv()) or (it.roundToInt() shl shift)).hex()
                            }, Modifier.weight(1f).semantics { contentDescription = channel })
                        }
                    }
                }
            },
            dismissButton = { TextButton({ save(0); open = false }) { Text("恢复自动") } },
            confirmButton = { TextButton({ value?.let(save); open = false }, enabled = value != null) { Text("完成") } })
    }
}

@Composable
internal fun Swatch(color: Color) {
    Spacer(Modifier.size(26.dp).background(color, CircleShape).border(1.dp, Ink.copy(alpha = .16f), CircleShape))
}
